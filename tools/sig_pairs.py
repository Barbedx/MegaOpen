"""sig_pairs.py - the test that pins every Vehicle SIG_ constant to its kMeta name.

    py -3 tools/sig_pairs.py          rewrite test_every_signal_constant_names_its_row
                                      in test/test_vehicle/test_vehicle.cpp

Signals.cpp's kMeta is indexed by the order of Signals.h's enum Sig. Its size is
static_assert'ed, its order is not. Run this after adding, dropping or moving a
signal, and read the diff: a moved name shows there.
"""
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def pairs():
    h = open(os.path.join(ROOT, "src", "vehicle", "Signals.h"), encoding="utf-8").read()
    c = open(os.path.join(ROOT, "src", "vehicle", "Signals.cpp"), encoding="utf-8").read()
    body = h[h.index("enum Sig"):]
    body = body[:body.index("};")]
    enum = []
    for line in body.splitlines():
        line = line.split("//")[0].strip()
        m = re.match(r"(SIG_[A-Z0-9_]+)\s*(=\s*[^,]+)?,?$", line)
        if not m or (m.group(2) and "SIG_" in m.group(2)):
            continue                                  # not a constant, or an alias / range bound
        if m.group(1) == "SIG_USER_0":
            break
        enum.append(m.group(1))
    t = c[c.index("kMeta[]"):]
    t = t[:t.index("};")]
    names = re.findall(r'^\s*\{"([a-z0-9_]*)",', t, re.M)
    return [(e, n) for e, n in zip(enum, names) if n]


def write(pairs):
    p = os.path.join(ROOT, "test", "test_vehicle", "test_vehicle.cpp")
    s = open(p, encoding="utf-8").read()
    start = "// ---- every SIG_ constant names its own table row (generated) ----"
    body = start + """
// The table (Signals.cpp kMeta) is indexed by the enum's order; its size is
// static_assert'ed, its order is not: a signal added in one place and another
// dropped elsewhere keeps the count and moves every name in between (2.0.2:
// boost added, wifi_rssi dropped, on two branches). Each constant against the
// name it must give. tools/sig_pairs.py writes this list from
// the two files: run it again when a signal is added, dropped or moved.
void test_every_signal_constant_names_its_row()
{
    struct P { uint8_t s; const char* name; };
    static const P kPairs[] = {
""" + "".join('        {%s, "%s"},\n' % (e, n) for e, n in pairs) + """    };
    for (const P& p : kPairs) TEST_ASSERT_EQUAL_STRING_MESSAGE(p.name, meta(p.s).name, p.name);
}
"""
    if start in s:
        a = s.index(start); b = s.index("\n}\n", a) + 3
        s = s[:a] + body + s[b:]
    else:
        s = s.replace("\nint main(", "\n" + body + "\nint main(", 1)
        s = s.replace("    return UNITY_END();", "    RUN_TEST(test_every_signal_constant_names_its_row);\n    return UNITY_END();", 1)
    open(p, 'w', encoding='utf-8', newline='').write(s)
    print(len(pairs), "pairs")


if __name__ == "__main__":
    write(pairs())
