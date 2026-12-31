#!/usr/bin/env python3
"""Looks in the DEX files of an APK for code that uses a class, method or field it has no access to
(issue #417, spec R11).

Usage: check_access.py <app.apk>

R8 moves classes into other packages. A class that is visible only in its package has to stay with
those that use it, or become public. A keep rule without `allowaccessmodification` forbids R8 the
second, and in the release tests R8 9.5 then moved a user of such a class all the same: Android
answers with an IllegalAccessError, but only in the moment that code runs. In code that runs seldom,
such as the handling of an error, no test may ever get there. So this reads the finished code.

It follows Android's rules for access: a public one is open to all, one without a modifier to its
package, a protected one also to subclasses, a private one to its class. What a class of Android
declares is not looked at. The cases are in .github/release/test_check_access.py. Prints one line, or
every use without access and exits with 1.
"""

import re
import struct
import sys
import zipfile

PUBLIC, PRIVATE, PROTECTED = 1, 2, 4
NO_INDEX = 0xFFFFFFFF


def _widths():
    """Length of each instruction in units of 16 bits, by opcode (Dalvik bytecode, DEX 039)."""
    width = [1] * 256
    for length, ranges in {
        2: "02 05 08 13 15 16 19 1a 1c 1f 20 22 23 29 2d-3d 44-6d 90-af d0-e2 fe ff",
        3: "03 06 09 14 17 1b 24-26 2a-2c 6e-72 74-78 fc fd",
        4: "fa fb",
        5: "18",
    }.items():
        for item in ranges.split():
            first, _, last = item.partition("-")
            for opcode in range(int(first, 16), int(last or first, 16) + 1):
                width[opcode] = length
    return width


WIDTH = _widths()
TYPE_USES = {0x1C, 0x1F, 0x20, 0x22, 0x23, 0x24, 0x25}
FIELD_USES = set(range(0x52, 0x6E))
METHOD_USES = set(range(0x6E, 0x73)) | set(range(0x74, 0x79)) | {0xFA, 0xFB}


class DexClass:
    def __init__(self, name, flags, parent, interfaces):
        self.name, self.flags, self.parent, self.interfaces = name, flags, parent, interfaces
        self.fields, self.methods = {}, {}


class Dex:
    def __init__(self, data):
        self.data = data
        if data[:4] != b"dex\n":
            raise ValueError("not a DEX file")
        head = struct.unpack_from("<14I", data, 56)
        strings, self.string_ids, types, type_ids, protos, proto_ids, fields, field_ids, methods, method_ids, self.class_count, self.class_defs = head[:12]
        self.types = [self.string(index) for index in struct.unpack_from(f"<{types}I", data, type_ids)]
        prototypes = []
        for index in range(protos):
            _, returned, parameters = struct.unpack_from("<3I", data, proto_ids + 12 * index)
            prototypes.append(f"({''.join(self.type_list(parameters))}){self.types[returned]}")
        self.fields, self.methods = [], []
        for index in range(fields):
            owner, kind, name = struct.unpack_from("<HHI", data, field_ids + 8 * index)
            self.fields.append((self.types[owner], (self.string(name), self.types[kind])))
        for index in range(methods):
            owner, prototype, name = struct.unpack_from("<HHI", data, method_ids + 8 * index)
            self.methods.append((self.types[owner], (self.string(name), prototypes[prototype])))
        self.code = []  # (class, method, offset)
        self.classes = [self.read_class(self.class_defs + 32 * index) for index in range(self.class_count)]

    def uleb(self, at):
        result = shift = 0
        while True:
            byte = self.data[at]
            at += 1
            result |= (byte & 0x7F) << shift
            if byte < 0x80:
                return result, at
            shift += 7

    def string(self, index):
        (at,) = struct.unpack_from("<I", self.data, self.string_ids + 4 * index)
        _, at = self.uleb(at)
        return self.data[at:self.data.index(b"\0", at)].decode("utf-8", errors="replace")

    def type_list(self, at):
        if not at:
            return []
        (size,) = struct.unpack_from("<I", self.data, at)
        return [self.types[index] for index in struct.unpack_from(f"<{size}H", self.data, at + 4)]

    def read_class(self, at):
        index, flags, parent, interfaces, _, _, content, _ = struct.unpack_from("<8I", self.data, at)
        found = DexClass(self.types[index], flags, None if parent == NO_INDEX else self.types[parent], self.type_list(interfaces))
        if not content:
            return found
        counts = []
        for _ in range(4):
            count, content = self.uleb(content)
            counts.append(count)
        for count in counts[:2]:
            member = 0
            for _ in range(count):
                step, content = self.uleb(content)
                access, content = self.uleb(content)
                member += step
                found.fields[self.fields[member][1]] = access
        for count in counts[2:]:
            member = 0
            for _ in range(count):
                step, content = self.uleb(content)
                access, content = self.uleb(content)
                code, content = self.uleb(content)
                member += step
                key = self.methods[member][1]
                found.methods[key] = access
                if code:
                    self.code.append((found.name, key[0], code))
        return found

    def uses(self, at):
        """What the code at this offset uses: sets of types, fields and methods, by index."""
        types, fields, methods = set(), set(), set()
        tries, size = struct.unpack_from("<H", self.data, at + 6)[0], struct.unpack_from("<I", self.data, at + 12)[0]
        units = struct.unpack_from(f"<{size}H", self.data, at + 16)
        here = 0
        while here < size:
            unit = units[here]
            opcode = unit & 0xFF
            if opcode == 0 and unit:  # the table of a switch or an array, not an instruction
                if unit == 0x0100:
                    here += units[here + 1] * 2 + 4
                elif unit == 0x0200:
                    here += units[here + 1] * 4 + 2
                elif unit == 0x0300:
                    here += (units[here + 1] * (units[here + 2] | units[here + 3] << 16) + 1) // 2 + 4
                else:
                    raise ValueError(f"unknown table {unit:#06x}")
                continue
            if opcode in METHOD_USES:
                methods.add(units[here + 1])
            elif opcode in FIELD_USES:
                fields.add(units[here + 1])
            elif opcode in TYPE_USES:
                types.add(units[here + 1])
            here += WIDTH[opcode]
        if tries:
            at += 16 + 2 * (size + size % 2) + 8 * tries
            handlers, at = self.uleb(at)
            for _ in range(handlers):
                count, at = self.uleb(at)  # signed: a value below 1 says that a "catch all" follows
                if count & 0x40:
                    count -= 0x80
                for _ in range(abs(count)):
                    kind, at = self.uleb(at)
                    _, at = self.uleb(at)
                    types.add(kind)
                if count <= 0:
                    _, at = self.uleb(at)
        return types, fields, methods


def package(name):
    return name.rpartition("/")[0]


def readable(name):
    return name[1:-1].replace("/", ".") if name.startswith("L") else name


class Access:
    def __init__(self, files):
        self.files = [Dex(data) for data in files]
        self.classes = {found.name: found for dex in self.files for found in dex.classes}

    def declaring(self, name, key, table):
        """The class of the APK that declares this member, seen from `name`; None if Android might."""
        queue, seen = [name], set()
        while queue:
            found = self.classes.get(queue.pop(0))
            if found is None or found.name in seen:
                continue
            seen.add(found.name)
            if key in getattr(found, table):
                return found
            queue += ([found.parent] if found.parent else []) + found.interfaces
        return None

    def extends(self, name, ancestor):
        while name in self.classes:
            if name == ancestor:
                return True
            name = self.classes[name].parent
        return False

    def class_problem(self, user, name):
        found = self.classes.get(name.lstrip("["))
        if found is None or found.flags & PUBLIC or package(found.name) == package(user):
            return None
        return f"{readable(user)} uses the class {readable(found.name)}, which only its package may"

    def member_problem(self, user, name, key, table):
        problem = self.class_problem(user, name)
        if problem:
            return problem
        found = self.declaring(name, key, table)
        if found is None:
            return None
        flags = getattr(found, table)[key]
        if flags & PUBLIC or found.name == user:
            return None
        if not flags & PRIVATE and (package(found.name) == package(user) or flags & PROTECTED and self.extends(user, found.name)):
            return None
        return f"{readable(user)} uses {readable(found.name)}.{key[0]}, which it has no access to"

    def problems(self):
        found = set()
        for dex in self.files:
            for one in dex.classes:
                for name in [one.parent, *one.interfaces]:
                    if name:
                        found.add(self.class_problem(one.name, name))
            by_class = {}
            for user, _, at in dex.code:
                for total, more in zip(by_class.setdefault(user, (set(), set(), set())), dex.uses(at)):
                    total |= more
            for user, (types, fields, methods) in by_class.items():
                found.update(self.class_problem(user, dex.types[index]) for index in types)
                found.update(self.member_problem(user, *dex.fields[index], "fields") for index in fields)
                found.update(self.member_problem(user, *dex.methods[index], "methods") for index in methods)
        return sorted(found - {None})


def main(argv):
    if len(argv) != 1:
        print(__doc__)
        return 2
    with zipfile.ZipFile(argv[0]) as archive:
        files = [archive.read(name) for name in archive.namelist() if re.fullmatch(r"(?:.*/)?classes\d*\.dex", name)]
    if not files:
        print(f"::error::{argv[0]}: no DEX file found")
        return 1
    access = Access(files)
    problems = access.problems()
    for problem in problems[:50]:
        print(problem)
    if problems:
        print(f"::error::{argv[0]}: {len(problems)} uses without access; Android would throw an IllegalAccessError there")
        return 1
    methods = sum(len(dex.code) for dex in access.files)
    print(f"Access: {len(access.classes)} classes, {methods} methods with code, every use is allowed")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
