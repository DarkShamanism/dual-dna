#pragma once
#include <stdint.h>
// Order of the shared pictures.
enum { RR_DEPTH, RR_MOTION, RR_NORMALS, RR_ALBEDO, RR_NOISY, RR_CLEAN, RR_COUNT };
#pragma pack(push, 8)
struct RrShared { void* images[RR_COUNT]; uint64_t bytes[RR_COUNT]; void* fence; };          // 104 bytes
struct RrFrame { uint64_t wait, signal; float delta[3]; float nearest, farthest; uint32_t index, reset; float ms; float view[16], projection[16]; }; // 176 bytes
struct RrOpen { const char* card; const wchar_t* folder; int w, h; RrShared* out; char* error; int room; };                // 44 bytes used
#pragma pack(pop)
extern "C" {
__declspec(dllexport) void* rrOpen(const RrOpen* o);
__declspec(dllexport) int rrRun(void* self, RrFrame* f);
struct RrKey { uint32_t key; float value, usual; uint32_t set; };
// One of AMD's settings: tells its usual value, and changes it if set.
__declspec(dllexport) int rrKey(void* self, RrKey* k);
__declspec(dllexport) void rrClose(void* self);
}
