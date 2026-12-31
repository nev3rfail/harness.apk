# Writes app/src/main/assets/panel-classes.txt: the app's own classes a process
# has loaded once a summon's first frame has drawn, read from a heap dump.
#
#   adb install -r -d app/build/outputs/apk/debug/app-debug.apk
#   adb shell cmd package compile -m verify -f dev.harness   # so the warm-up stays off
#   adb shell am force-stop dev.harness; adb shell input keyevent KEYCODE_ASSIST
#   # wait for "first frame drawn" in logcat -s AskAgent, then:
#   adb shell am dumpheap "$(adb shell pidof dev.harness)" /data/local/tmp/panel.hprof
#   adb pull /data/local/tmp/panel.hprof
#   python3 scripts/panel-classes.py panel.hprof app/build/outputs/apk/debug/app-debug.apk app/src/main/assets/panel-classes.txt
#
# A dump in which the warm-up ran holds the previous list's classes and is
# refused. Classes named for one range of API levels (`Api29Impl`, `$Impl30`,
# `GraphicsLayerV29`, `ReflectionHolder` and the like) are left out, the one
# for the running level too: a summon loads them on any level, and
# initializing one outside its range does work no summon does. The match is by
# name and approximate: a holder named with a letter (`...MethodsO`) stays.
import re, struct, sys, zipfile
def hprof_classes(path):
    d = open(path, 'rb').read()
    i = d.index(b'\0') + 1
    idsize = struct.unpack('>I', d[i:i+4])[0]; i += 12
    rid = lambda o: int.from_bytes(d[o:o+idsize], 'big')
    strings, names = {}, []
    while i < len(d):
        tag = d[i]; length = struct.unpack('>I', d[i+5:i+9])[0]; body = i + 9
        if tag == 0x01:
            strings[rid(body)] = d[body+idsize:body+length].decode('utf-8', 'replace')
        elif tag == 0x02:
            names.append(rid(body + 4 + idsize + 4))
        i = body + length
    return [strings.get(n, '').replace('/', '.') for n in names]
def uleb(b, o):
    r = s = 0
    while True:
        x = b[o]; o += 1; r |= (x & 0x7f) << s; s += 7
        if x < 0x80: return r, o
def dex_classes(b):
    sz, so, tz, to = struct.unpack_from('<IIII', b, 0x38)
    cz, co = struct.unpack_from('<II', b, 0x60)
    def string(i):
        off = struct.unpack_from('<I', b, so + 4*i)[0]
        n, o = uleb(b, off)
        return b[o:b.index(b'\0', o)].decode('utf-8', 'replace')
    out = []
    for k in range(cz):
        t = struct.unpack_from('<I', b, co + 32*k)[0]
        desc = string(struct.unpack_from('<I', b, to + 4*t)[0])
        out.append(desc[1:-1].replace('/', '.'))
    return out
apk = zipfile.ZipFile(sys.argv[2]); own = set()
for n in apk.namelist():
    if n.startswith('classes') and n.endswith('.dex'): own.update(dex_classes(apk.read(n)))
loaded = [c for c in dict.fromkeys(hprof_classes(sys.argv[1])) if c in own]
if 'apk.harness.assist.WarmKt$warmPanel$1' in loaded:
    sys.exit('the warm-up ran in this process; verify the app first (cmd package compile -m verify -f) and dump again')
per_level = re.compile(r'Api\d+|\$(Impl|BuilderImpl|TypeImpl)\d+|ReflectionHolder|CompatInternal\d+|V\d+$')
loaded = [c for c in loaded if not per_level.search(c)]
for per, name in [(True, 'androidx.tracing.TraceApi29Impl'), (True, 'androidx.emoji2.text.EmojiCompat$CompatInternal19'),
                  (True, 'androidx.core.view.ViewCompat$Api29Impl'), (True, 'androidx.compose.ui.graphics.layer.GraphicsLayerV29'),
                  (False, 'apk.harness.assist.PanelSession'), (False, 'kotlin.collections.CollectionsKt___CollectionsKt')]:
    assert bool(per_level.search(name)) == per, name
open(sys.argv[3], 'w', newline='\n').write('\n'.join(loaded) + '\n')
print(len(own), 'classes in the APK;', len(loaded), 'of them loaded')
