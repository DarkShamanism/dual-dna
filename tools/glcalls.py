"""Lists every LWJGL OpenGL method that classes in the given jars call: name, descriptor, and the calling classes."""
import os, struct, sys, zipfile, collections
def calls(b):
    n, = struct.unpack_from('>H', b, 8); cp = [None]*n; p = 10; i = 1
    while i < n:
        t = b[p]
        if t == 1: l, = struct.unpack_from('>H', b, p+1); cp[i] = b[p+3:p+3+l].decode('utf8', 'replace'); p += 3+l
        elif t in (3, 4): p += 5
        elif t in (5, 6): p += 9; i += 1
        elif t in (7, 8, 16, 19, 20): cp[i] = struct.unpack_from('>H', b, p+1)[0]; p += 3
        elif t == 15: p += 4
        else: cp[i] = (t,)+struct.unpack_from('>HH', b, p+1); p += 5
        i += 1
    acc, this = struct.unpack_from('>HH', b, p)
    out = set()
    for c in cp:
        if isinstance(c, tuple) and c[0] in (10, 11):
            o = cp[cp[c[1]]]
            if o.startswith('org/lwjgl/opengl/') and not o.endswith(('Capabilities', '/GL', 'Callback', 'CallbackI')):
                _, a, d = cp[c[2]]; out.add((cp[a], cp[d]))
    return cp[cp[this]], acc, out
def scan(jars):
    f = collections.defaultdict(set); classes = {}
    for j in jars:
        z = zipfile.ZipFile('\\\\?\\' + os.path.abspath(j))
        for n in z.namelist():
            if n.endswith('.class'):
                b = z.read(n)
                if b'org/lwjgl/opengl/' in b:
                    c, acc, o = calls(b)
                    if o: classes[c] = acc
                    for x in o: f[x].add(c)
    return f, classes
if __name__ == '__main__':
    f, classes = scan(sys.argv[1:])
    for (n, d), c in sorted(f.items()): print(n, d, len(c))
    print('\n'.join(('I ' if a & 0x200 else '  ')+c for c, a in sorted(classes.items())))
