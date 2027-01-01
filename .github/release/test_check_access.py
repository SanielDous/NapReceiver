#!/usr/bin/env python3
"""Self-test of check_access.py on a small real DEX file. Run: python3 -I .github/release/test_check_access.py"""

import base64
import contextlib
import importlib.util
import io
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path

spec = importlib.util.spec_from_file_location("check_access", Path(__file__).with_name("check_access.py"))
check_access = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_access)

# Made with javac and D8 (--release --min-api 33). The classes of q were compiled while everything in p
# was public; then p was compiled again with less:
#   package p;
#   class Hidden { public static int number() { return 1; } }
#   class HiddenError extends RuntimeException { }
#   public class Base { private int secret; static void inside() { } protected void below() { } public void open() { } }
#   public class Neighbour { public static int ok() { Base.inside(); return Hidden.number(); } }
#   package q;
#   class UsesClass { static int run() { return Hidden.number(); } }
#   class ExtendsClass extends Hidden { }
#   class Catches { static void run(Runnable r) { try { r.run(); } catch (HiddenError e) { r.run(); } } }
#   class UsesMethod { static void run() { Base.inside(); } }
#   class UsesField { static int run(Base b) { return b.secret; } }
#   class Allowed extends Base { int run(int x) { below(); open(); <an array with values and a sparse switch over x> } }
DEX = zlib.decompress(base64.b85decode(
    'c-nndO>7%Q6n?wwwRhKl8#`%|l7`e&6^A4aPLW8AP-z>~h?JsM^#uuOZ4b>R_S*5<#ZpC;h$3+*q7qy{>H!W#q9Beva0n9Of`obu;y}4nNO0(('
    '5*0{=Z+2!K$8A{a+c)3$X5M=<JL{b)>soX33-oJT{cYmCqj$OwzOKAGKlb^XH!pv8=JeU?_YI;Z5p_$)G9<6pp&cfn+rR@r2aYL33fFNP=VM?k'
    '*yAcRblB90et`W6_!+ndJOus${spus(I_wjyb4?Z9H0ek0UrRL0$%~&0zU%30Dk~~0e=IJ05wKr0z<$!a0qw?covugBB%+5Fby(E)EEa6KoUp+'
    'X*stcfKNON900~hj1Mne+HcT^%Jywt^i4@VD%;z-82dEwb<zT#3Ofm_NgnC5<I*0K_E3;d>*allcuv7%JxeqZ%uR4Z#xdl01DPj-c?-XZ$dkbu'
    '2p;cQ3iO2J2~;{6tdHPHS$BlQGgstXL%SW@yFQ_=O1mTd;hJd!_MY^|2I3D(dtdqu$-`$dBJCsTHwW^E{)8N84Lrxte^C14`;0##{fT}21?f-j'
    '<3DcDW0xZLi4y#XuFCz=wAH|)^!4RR#!mM%-j|2m2xhVov@Pu77<zK$ecbY}o}C2u>=f>qk<3))xy*^o`6K7kq#sU13Z)4uM8~LbAWMa#Daz_s'
    'wL;0HVZAw|P@$wzT1zWwHLJ%dt!H%;_e=-SPw5dot?$-;tyjAyYZv<Uo=$zbLLbZeTeet*(26~Q9!fM4#`vTcBerK<Zs;^H``vnOJRvW?KGVgX'
    'J15`yu>Z{`)=Bi`fF53<F4liH{{KJMFm{S!!3~ITaH0V!5alFF{DGzRzGvaPr&9Dq*K^x1k$J-L+3cEg$)WgZw_0VMAhsY&tyZHY6lIyzWsVif'
    'tZ*e?bG(cBv*k5bX%}g@PdnG~Jf~b^MVi>Fw%s~g>Q-2@?KZq387s{^&tD`9Es?QE>0Ud?UZf<1*O+^8wcO}{##c7-FV|{~w^>z?lTN#`%KReP'
    'AWPjg^Q!*In&bO?=tlm6&j#r$E~{a1O42i|z1rZsmqkq3g0tnz>6b_?t&sZ0GU;W8>=bo9->ou=dYyWiwMcEOQ>4*k9%-$PM^T?uTC7dilq*+G'
    'y>K~Kb}H+rEVr1evTklVS83FnZq4B<F;j0;85}KEV^|J2R~>%_bE>TSow}b}e9Ni%Y&utWy&0$J<`(DYdt|2WtTkE#lIwA4ZaQ}f^&<gdFU&qa'
    'JHL>72OB_DN!7MCBY#?|u^Ed*b}UudvG}ftZE{sHZ^igNF~L5HaoySyI{%MWlmzrUMw;#hJ{#<JLoqf@J|+Wp%j9|%t-GdTd>^n8un#T8co?uz'
    'urI*2t;hfGxDC$=YTtQ5>pL@q`<R~_xE7urqO^N{P^QGUn4clEDWUWCNU=pM{{2;_L@s{DAlWDQ4%s3;Kezk`<{J-_'
))


class CheckAccessTest(unittest.TestCase):
    def run_main(self, files):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "app.apk"
            with zipfile.ZipFile(path, "w") as archive:
                for name, data in files.items():
                    archive.writestr(name, data)
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = check_access.main([str(path)])
        return code, out.getvalue()

    def test_every_use_without_access_is_named_and_no_other(self):
        code, out = self.run_main({"classes.dex": DEX})
        self.assertEqual(code, 1)
        self.assertEqual(out.splitlines()[:-1], [
            "q.Catches uses the class p.HiddenError, which only its package may",
            "q.ExtendsClass uses the class p.Hidden, which only its package may",
            "q.UsesClass uses the class p.Hidden, which only its package may",
            "q.UsesField uses p.Base.secret, which it has no access to",
            "q.UsesMethod uses p.Base.inside, which it has no access to",
        ])
        self.assertIn("::error::", out)
        self.assertIn("5 uses", out)

    def test_the_same_code_with_everything_public_passes(self):
        access = check_access.Access([DEX])
        for found in access.classes.values():
            found.flags |= check_access.PUBLIC
            for table in (found.fields, found.methods):
                for key in table:
                    table[key] = check_access.PUBLIC
        self.assertEqual(access.problems(), [])

    def test_an_apk_without_code_is_refused(self):
        code, out = self.run_main({"AndroidManifest.xml": b""})
        self.assertEqual(code, 1)
        self.assertIn("no DEX file", out)


if __name__ == "__main__":
    unittest.main()
