#!/usr/bin/env python3
"""Self-test of check_resources.py; run with python3 -I from the root of the repository."""
import importlib.util
import sys
from pathlib import Path

spec = importlib.util.spec_from_file_location("check_resources", Path(__file__).with_name("check_resources.py"))
check_resources = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_resources)

DUMP = """Binary APK
Package name=io.github.sanieldous.napreceiver id=7f
  type drawable id=02 entryCount=1
    resource 0x7f020000 drawable/ic_stat_monitor
      () (file) res/a.xml type=XML
  type string id=0a entryCount=2
    resource 0x7f0a0000 string/alarm_title
      () "No connection to the camera"
      (de) "Keine Verbindung"
      (pt-rBR) "Sem (nenhuma) ligação"
    resource 0x7f0a0001 string/action_acknowledge
      () "Acknowledge alarm"
      (de) "Alarm bestätigen"
"""
failed = 0


def check(what, condition):
    global failed
    print(("ok   " if condition else "FAIL ") + what)
    failed += not condition


found = check_resources.resources(DUMP)
check("the dump is read", found == {"drawable/ic_stat_monitor": {""}, "string/alarm_title": {"", "de", "pt-rBR"},
                                    "string/action_acknowledge": {"", "de"}})
languages = ["de", "pt-rBR"]
check("complete is fine", check_resources.missing(found, languages, ["drawable/ic_stat_monitor", "string/alarm_title"]) == [])
check("a language that is gone is named", check_resources.missing(found, languages, ["string/action_acknowledge"])
      == ["string/action_acknowledge has no text for pt-rBR"])
check("a resource that is gone is named", check_resources.missing(found, languages, ["layout/video_view"]) == ["layout/video_view is missing"])
languages, names = check_resources.expected()
check("the sources name the languages", languages == ["de", "es", "fr", "it", "nl", "pl", "pt-rBR"])
check("the sources name the icon and the layout", {"drawable/ic_stat_monitor", "layout/video_view"} <= set(names))
strings = (check_resources.RES / "values/strings.xml").read_text(encoding="utf-8")
check("the words exist", all(f'name="{word}"' in strings for word in check_resources.WORDS))
sys.exit(1 if failed else 0)
