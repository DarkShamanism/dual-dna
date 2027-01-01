"""Writes Tap.java, TapReplay.java and TapNames.java: a recorder and a replayer for every OpenGL call that changes something.
Usage: python tools/taps.py calls.txt...   where each file is an output of glcalls.py"""
import re, sys
lines = [l for f in sys.argv[1:] for l in open(f, encoding='utf8').read().split('\n')]
# Which arguments are object names. T texture, B buffer, P program or shader, F framebuffer, V vertex array, M sampler, L uniform location, K uniform block
OBJ = {
 'glAttachShader': 'PP', 'glDetachShader': 'PP', 'glBindAttribLocation': 'P', 'glBindFragDataLocation': 'P', 'glBindBuffer': '-B', 'glBindBufferBase': '--B', 'glBindBufferRange': '--B',
 'glBindFramebuffer': '-F', 'glBindImageTexture': '-T', 'glBindSampler': '-M', 'glBindTexture': '-T', 'glBindTextureUnit': '-T', 'glBindVertexArray': 'V', 'glBindVertexBuffer': '-B',
 'glBlitNamedFramebuffer': 'FF', 'glClearNamedFramebufferfv': 'F', 'glClearNamedFramebufferiv': 'F', 'glClearNamedFramebufferuiv': 'F', 'glClearTexImage': 'T', 'glCompileShader': 'P',
 'glCopyImageSubData': 'T-----T', 'glCopyNamedBufferSubData': 'BB', 'glCopyTextureSubImage2D': 'T', 'glFramebufferTexture2D': '---T', 'glGenerateTextureMipmap': 'T', 'glLinkProgram': 'P',
 'glNamedBufferData': 'B', 'glNamedBufferStorage': 'B', 'glNamedBufferSubData': 'B', 'glNamedFramebufferDrawBuffers': 'F', 'glNamedFramebufferReadBuffer': 'F', 'glNamedFramebufferTexture': 'F-T',
 'glSamplerParameterf': 'M', 'glSamplerParameteri': 'M', 'glSamplerParameteriv': 'M', 'glTexBuffer': '--B', 'glTextureParameterf': 'T', 'glTextureParameteri': 'T', 'glTextureParameteriv': 'T',
 'glFramebufferTexture': '--T', 'glShaderSource': 'P', 'glUniformBlockBinding': 'PK', 'glUseProgram': 'P', 'glDeleteBuffers': 'B', 'glDeleteFramebuffers': 'F', 'glDeleteProgram': 'P', 'glDeleteSamplers': 'M', 'glDeleteShader': 'P', 'glDeleteTextures': 'T', 'glDeleteVertexArrays': 'V',
}
NEW = {'glCreateBuffers': 'B', 'glCreateFramebuffers': 'F', 'glCreateProgram': 'P', 'glCreateShader': 'P', 'glCreateTextures': 'T', 'glGenBuffers': 'B', 'glGenFramebuffers': 'F', 'glGenSamplers': 'M', 'glGenTextures': 'T', 'glGenVertexArrays': 'V'}
# Drawing and other work on the card: done only by the card whose turn it is
WORK = re.compile(r'gl((Multi)?Draw(Arrays|Elements)|Clear($|Buffer|Named|TexImage)|Blit|Dispatch|CopyTex|CopyImage|Generate|MemoryBarrier)')
SKIP = re.compile(r'(gl(Get|Check|Debug|Map|Unmap|Flush|Object|Label|Push|Pop|ReadPixels|Max|Fence|ClientWait|DeleteSync|BeginQuery|EndQuery|GenQueries|DeleteQueries|BindImageTextureEXT|TexImage|TexSubImage|PixelStore|BindSamplers|Is[A-Z]|QueryCounter|WaitSync|Color4f|Fog|LoadMatrix|MatrixMode|VertexAttribDivisorARB|VertexAttribIPointerEXT)|wgl)')
CUSTOM = ['glGetUniformLocation(ILjava/lang/CharSequence;)I', 'glGetUniformBlockIndex(ILjava/lang/CharSequence;)I', 'glGetActiveUniformBlockName(II)Ljava/lang/String;', 'nglShaderSource(IIJJ)V', 'nglBufferSubData(IJJJ)V', 'nglMultiDrawElementsBaseVertex(IJIJIJ)V',
 'glTexImage1D(IIIIIIILjava/nio/ByteBuffer;)V', 'glTexImage2D(IIIIIIIILjava/nio/ByteBuffer;)V', 'glTexImage3D(IIIIIIIIILjava/nio/ByteBuffer;)V', 'glTexSubImage2D(IIIIIIIIJ)V', 'glTexSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V',
 'glGenTextures([I)V', 'glDeleteTextures([I)V', 'glPixelStorei(II)V', 'glBindSamplers(I[I)V', 'glGenBuffers([I)V']
JT = {'I': 'int', 'J': 'long', 'F': 'float', 'D': 'double', 'Z': 'boolean', '[I': 'int[]', '[F': 'float[]', 'Ljava/nio/ByteBuffer;': 'ByteBuffer', 'Ljava/nio/FloatBuffer;': 'FloatBuffer', 'Ljava/lang/CharSequence;': 'CharSequence', 'V': 'void'}
MAP = {'T': 'tex', 'B': 'buf', 'P': 'prog', 'F': 'fbo', 'V': 'vao', 'M': 'smp'}
tap, rep, names, sigs = [], [], {}, list(CUSTOM)
code = 100
for l in lines:
    m = re.match(r'(n?w?gl\w+) (\((.*)\)(\S+)) \d+$', l)
    if not m: continue
    name, desc, args, ret = m.groups()
    if name+desc in CUSTOM or name+desc in sigs or SKIP.match(name): continue
    if name == 'glBlendFuncSeparateiARB': real = 'glBlendFuncSeparatei'
    else: real = name
    types = re.findall(r'\[.|L[^;]+;|.', args)
    obj = OBJ.get(name, '').ljust(len(types), '-')
    if name.startswith('glUniform') and name != 'glUniformBlockBinding': obj = 'L' + obj[1:]
    sigs.append(name+desc); names[code] = name
    params = ', '.join(f'{JT[t]} a{i}' for i, t in enumerate(types)); call = f'GL46C.{real}(' + ', '.join(f'a{i}' for i in range(len(types))) + ')'
    if name in NEW:
        tap.append(f'''	public static int {name}({params}) {{
		int id = {call};
		if (rec()) {{ created({int(name in ("glCreateTextures", "glGenTextures", "glCreateProgram"))}); b.put({code}); {"b.put(a0); " if types else ""}b.put(id); end(); }}
		return id;
	}}''')
        n = 'a[p + 1]' if types else ''
        rep.append(f'''			case {code} -> {{ int id = GL46C.{name}({n}); {MAP[NEW[name]]} = set({MAP[NEW[name]]}, a[p + {1+len(types)}], id); {"programs.remove(a[p + %d]); " % (1+len(types)) if NEW[name] == "P" else ""}p += {2+len(types)}; }}''')
        code += 1; continue
    put, get, pos, dyn = [], [], 1, ''
    storage = 'BufferStorage' in name
    for i, (t, o) in enumerate(zip(types, obj)):
        at = f'a[p + {pos}]' if not dyn else f'a[p + {pos} + Math.max(n, 0)]'
        if t in 'IZ':
            put.append(f'b.put(a{i}{" ? 1 : 0" if t == "Z" else ""});')
            v = f'{at} != 0' if t == 'Z' else at
            if o in MAP: v = f'get({MAP[o]}, {at})'
            if o == 'L': v = f'location({at})'
            if o == 'K': v = f'block(a[p + 1], {at})'
            if storage and i == len(types)-1: v = f'{at} & ~0x2C3 | 0x100'
            get.append(v); pos += 1
        elif t == 'F': put.append(f'b.put(Float.floatToRawIntBits(a{i}));'); get.append(f'Float.intBitsToFloat({at})'); pos += 1
        elif t == 'J': put.append(f'b.putLong(a{i});'); get.append(f'lng(a, p + {pos}{" + Math.max(n, 0)" if dyn else ""})'); pos += 2
        elif t == 'D': put.append(f'b.putLong(Double.doubleToRawLongBits(a{i}));'); get.append(f'Double.longBitsToDouble(lng(a, p + {pos}))'); pos += 2
        elif t == '[I': put.append(f'all(a{i});'); dyn = f'int n = a[p + {pos}];'; get.append(f'ints(a, p + {pos+1}, n)'); pos += 1
        elif t == '[F': put.append(f'all(a{i});'); dyn = f'int n = a[p + {pos}];'; get.append(f'floats(a, p + {pos+1}, n)'); pos += 1
        elif t.endswith('FloatBuffer;'): put.append(f'b.put(a{i}.remaining()); for (int x = a{i}.position(); x < a{i}.limit(); x++) b.put(Float.floatToRawIntBits(a{i}.get(x)));'); dyn = f'int n = a[p + {pos}];'; get.append(f'floats(a, p + {pos+1}, n)'); pos += 1
        elif t.endswith('ByteBuffer;'): put.append(f'b.putLong(a{i}.remaining()); b.putLong(copy(a{i}));'); get.append(f'lng(a, p + {pos}), lng(a, p + {pos+2})'); pos += 4
        elif t.endswith('CharSequence;'): put.append(f'text(a{i});'); get.append(f'(String) o.get({at})'); pos += 1
        else: raise SystemExit(l)
    work = bool(WORK.match(name))
    glcall = real
    if any(t.endswith('ByteBuffer;') for t in types): glcall = 'n' + real
    if glcall == 'glUniformMatrix4fv' or glcall == 'glUniformMatrix3fv': pass
    if name == 'glBindFramebuffer': call = 'split(); ' + call
    if work: tap.append(f'''	public static void {name}({params}) {{
		if (main) {call};
		if (helper && rec()) {{ b.put({code}); {" ".join(put)} end(); }}
	}}''')
    else: tap.append(f'''	public static void {name}({params}) {{
		{call};
		if (rec()) {{ b.put({code}); {" ".join(put)} end(); }}
	}}''')
    extra = ''
    if name == 'glUseProgram': extra = 'use(a[p + 1]); '
    if name.startswith('glDelete') and obj[0] in MAP:
        k = MAP[obj[0]]
        extra += f'{k} = set({k}, a[p + 1], 0); ' + ('programs.remove(a[p + 1]); ' if k == 'prog' and 'Program' in name else '')
    first = 'draw(); ' if work and 'Draw' in name else ''
    rep.append(f'''			case {code} -> {{ {dyn} {first}GL46C.{glcall}({', '.join(get)}); {extra}p += {pos}{" + Math.max(n, 0)" if dyn else ""}; }}''')
    code += 1
head = '// Generated by tools/taps.py from the OpenGL calls Minecraft, Sodium, Iris and Distant Horizons make.\npackage rdna.dual.client.tap;\n\n'
D = 'src/client/java/rdna/dual/client/tap/'
import os; os.makedirs(D, exist_ok=True)
open(D+'Tap.java', 'w', encoding='utf8', newline='\n').write(head+'''import org.lwjgl.opengl.GL46C;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/** Stands in for LWJGL's OpenGL methods: performs each call on the main card and records it for the helper. */
@SuppressWarnings("unused")
public final class Tap extends TapBase {
''' + '\n'.join(tap) + '\n}\n')
open(D+'TapReplay.java', 'w', encoding='utf8', newline='\n').write(head+'''import org.lwjgl.opengl.GL46C;

import java.util.ArrayList;

/** Performs recorded calls on the helper card. */
public final class TapReplay extends TapReplayBase {
	@Override protected int step(int[] a, int p, ArrayList<Object> o) {
		switch (a[p]) {
''' + '\n'.join(rep) + '''
			default -> { return custom(a, p, o); }
		}
		return p;
	}
}
''')
open(D+'TapNames.java', 'w', encoding='utf8', newline='\n').write(head+'''import java.util.Map;
import java.util.Set;

public final class TapNames {
	/** Methods Tap has, as name and descriptor. */
	public static final Set<String> METHODS = Set.of(new String[] {
''' + ',\n'.join('\t\t"%s"' % s for s in sigs) + '''
	});
	private static final String[] CODES = {
''' + ',\n'.join('\t\t"%s"' % names[c] for c in sorted(names)) + '''
	};
	public static String of(int code) { return code >= 100 && code < 100 + CODES.length ? CODES[code - 100] : "op " + code; }
}
''')
cls = [l[2:].replace('/', '.') for l in lines if re.match(r'[ I] \S+/', l) and '/mixin/' not in l and 'eoforge' not in l]
cls = list(dict.fromkeys(cls))
os.makedirs('src/client/java/rdna/dual/client/mixin/tap', exist_ok=True)
open('src/client/java/rdna/dual/client/mixin/tap/TapMixin.java', 'w', encoding='utf8', newline='\n').write('// Generated by tools/taps.py.\npackage rdna.dual.client.mixin.tap;\n\nimport org.spongepowered.asm.mixin.Mixin;\nimport org.spongepowered.asm.mixin.Pseudo;\n\n/** Adds nothing itself: naming these classes lets TapOnly redirect their OpenGL calls. */\n@Pseudo\n@Mixin(targets = {\n'
 + ',\n'.join('\t"%s"' % c for c in cls) + '\n}, remap = false, priority = 2000)\npublic class TapMixin {\n}\n')
print(len(tap), 'methods', code)
