// Runs the bridge without a game: a flat wall with random noise on it. test.exe card folder w h frames
#include "raygen.h"
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <d3d12.h>
int main(int n, char** a) {
	printf("sizes %zu %zu\n", sizeof(RrShared), sizeof(RrFrame));
	wchar_t dir[512]; MultiByteToWideChar(CP_UTF8, 0, a[2], -1, dir, 512);
	const int w = atoi(a[3]), h = atoi(a[4]), frames = atoi(a[5]); RrShared s; char e[300] = ""; float ms = 0; RrOpen o = { a[1], dir, w, h, &s, e, sizeof e };
	void* r = rrOpen(&o); if (!r) { printf("cannot start: %s\n", e); return 1; }
	printf("started, %.0f MB shared\n", (s.bytes[0] + s.bytes[1] + s.bytes[2] + s.bytes[3] + s.bytes[4] + s.bytes[5]) / 1048576.0);
	for (int i = 0; i < frames; i++) { RrFrame f = {}; f.wait = 0; f.signal = i + 1; f.nearest = 0.05f; f.farthest = 1000; f.index = i; f.reset = i == 0;
		for (int k = 0; k < 4; k++) f.view[k * 5] = f.projection[k * 5] = 1; const int c = rrRun(r, &f); if (c) { printf("frame %d: error %d\n", i, c); return 2; } ms = f.ms; Sleep(30); }
	printf("last %.2f ms\n", ms); rrClose(r); return 0;
}
