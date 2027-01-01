// AMD Ray Regeneration (FSR SDK 2.4, DirectX 12 only) for DualRDNA's OpenGL pictures.
// Makes pictures and a fence both sides can use, and runs AMD's denoiser between two values of that fence.
#include "raygen.h"
#include <windows.h>
#include <d3d12.h>
#include <dxgi1_6.h>
#include <wrl/client.h>
#include <stdio.h>
#include <string.h>
#include <string>
#include "ffx/api/include/ffx_api.h"
#include "ffx/api/include/dx12/ffx_api_dx12.h"
#include "ffx/denoisers/include/ffx_denoiser.h"
using Microsoft::WRL::ComPtr;

static const int TURNS = 4;
struct Turn { ComPtr<ID3D12CommandAllocator> memory; UINT64 done = 0; };
struct Rr {
	ComPtr<ID3D12Device> device; ComPtr<ID3D12CommandQueue> queue; ComPtr<ID3D12GraphicsCommandList> list;
	ComPtr<ID3D12Fence> fence, own; ComPtr<ID3D12Resource> images[RR_COUNT];
	ComPtr<ID3D12QueryHeap> clocks; ComPtr<ID3D12Resource> times;
	HANDLE event = nullptr; Turn turns[TURNS]; int turn = 0; UINT64 count = 0, frequency = 1; double ms = 0;
	RrShared handles = {}; int w = 0, h = 0; ffxContext context = nullptr;
	PfnFfxCreateContext create = nullptr; PfnFfxDestroyContext destroy = nullptr; PfnFfxDispatch dispatch = nullptr; PfnFfxQuery query = nullptr; PfnFfxConfigure configure = nullptr;
	void idle() {
		if (!queue || !own) return;
		const UINT64 v = ++count;
		if (SUCCEEDED(queue->Signal(own.Get(), v)) && own->GetCompletedValue() < v && SUCCEEDED(own->SetEventOnCompletion(v, event))) WaitForSingleObject(event, 3000);
	}
	~Rr() { idle(); if (context && destroy) destroy(&context, nullptr); if (event) CloseHandle(event); }
};
struct Failure { std::string what; };
static void ok(HRESULT r, const char* what) { if (FAILED(r)) { char t[160]; snprintf(t, sizeof t, "%s failed (0x%08lx)", what, (unsigned long)r); throw Failure{t}; } }

static const DXGI_FORMAT FORMATS[RR_COUNT] = { DXGI_FORMAT_R32_FLOAT, DXGI_FORMAT_R16G16B16A16_FLOAT, DXGI_FORMAT_R16G16B16A16_FLOAT, DXGI_FORMAT_R8G8B8A8_UNORM, DXGI_FORMAT_R16G16B16A16_FLOAT, DXGI_FORMAT_R16G16B16A16_FLOAT };

static void start(Rr& s, const char* card, const wchar_t* folder, int w, int h, RrShared* out) {
	s.w = w; s.h = h;
	ComPtr<IDXGIFactory4> factory; ok(CreateDXGIFactory2(0, IID_PPV_ARGS(&factory)), "DXGI");
	ComPtr<IDXGIAdapter1> adapter; bool found = false;
	for (UINT i = 0; factory->EnumAdapters1(i, &adapter) == S_OK; i++) {
		DXGI_ADAPTER_DESC1 d; adapter->GetDesc1(&d);
		char name[256]; WideCharToMultiByte(CP_UTF8, 0, d.Description, -1, name, sizeof name, nullptr, nullptr);
		if (!strcmp(name, card)) { found = true; break; }
		adapter.Reset();
	}
	if (!found) throw Failure{std::string(card) + " not found in DirectX 12"};
	ok(D3D12CreateDevice(adapter.Get(), D3D_FEATURE_LEVEL_12_0, IID_PPV_ARGS(&s.device)), "DirectX 12 device");

	const std::wstring dir(folder);
	if (!LoadLibraryW((dir + L"\\amd_fidelityfx_denoiser_dx12.dll").c_str())) throw Failure{"AMD's denoiser library did not load"};
	HMODULE loader = LoadLibraryW((dir + L"\\amd_fidelityfx_loader_dx12.dll").c_str());
	if (!loader) throw Failure{"AMD's DirectX 12 loader did not load"};
	s.create = (PfnFfxCreateContext)GetProcAddress(loader, "ffxCreateContext"); s.destroy = (PfnFfxDestroyContext)GetProcAddress(loader, "ffxDestroyContext");
	s.dispatch = (PfnFfxDispatch)GetProcAddress(loader, "ffxDispatch"); s.query = (PfnFfxQuery)GetProcAddress(loader, "ffxQuery");
	s.configure = (PfnFfxConfigure)GetProcAddress(loader, "ffxConfigure");
	if (!s.configure || !s.create || !s.destroy || !s.dispatch || !s.query) throw Failure{"AMD's loader lacks a function"};

	uint64_t versions = 0; ffxQueryDescGetVersions v = {};
	v.header.type = FFX_API_QUERY_DESC_TYPE_GET_VERSIONS; v.createDescType = FFX_API_EFFECT_ID_DENOISER; v.device = s.device.Get(); v.outputCount = &versions;
	if (s.query(nullptr, &v.header) != FFX_API_RETURN_OK || !versions) throw Failure{std::string("Ray Regeneration is not offered on the ") + card};

	D3D12_COMMAND_QUEUE_DESC q = {}; q.Type = D3D12_COMMAND_LIST_TYPE_COMPUTE; q.Priority = D3D12_COMMAND_QUEUE_PRIORITY_HIGH;
	ok(s.device->CreateCommandQueue(&q, IID_PPV_ARGS(&s.queue)), "queue"); s.queue->GetTimestampFrequency(&s.frequency);
	for (Turn& t : s.turns) ok(s.device->CreateCommandAllocator(q.Type, IID_PPV_ARGS(&t.memory)), "commands");
	ok(s.device->CreateCommandList(0, q.Type, s.turns[0].memory.Get(), nullptr, IID_PPV_ARGS(&s.list)), "commands"); s.list->Close();
	ok(s.device->CreateFence(0, D3D12_FENCE_FLAG_SHARED, IID_PPV_ARGS(&s.fence)), "shared fence");
	ok(s.device->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(&s.own)), "fence");
	s.event = CreateEventW(nullptr, FALSE, FALSE, nullptr);

	D3D12_HEAP_PROPERTIES local = {}; local.Type = D3D12_HEAP_TYPE_DEFAULT;
	for (int i = 0; i < RR_COUNT; i++) {
		D3D12_RESOURCE_DESC d = {}; d.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D; d.Width = w; d.Height = h; d.DepthOrArraySize = 1; d.MipLevels = 1;
		d.Format = FORMATS[i]; d.SampleDesc.Count = 1; d.Flags = D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS | D3D12_RESOURCE_FLAG_ALLOW_SIMULTANEOUS_ACCESS;
		ok(s.device->CreateCommittedResource(&local, D3D12_HEAP_FLAG_SHARED, &d, D3D12_RESOURCE_STATE_COMMON, nullptr, IID_PPV_ARGS(&s.images[i])), "shared picture");
		out->bytes[i] = s.device->GetResourceAllocationInfo(0, 1, &d).SizeInBytes;
		ok(s.device->CreateSharedHandle(s.images[i].Get(), nullptr, GENERIC_ALL, nullptr, &out->images[i]), "sharing a picture");
	}
	ok(s.device->CreateSharedHandle(s.fence.Get(), nullptr, GENERIC_ALL, nullptr, &out->fence), "sharing the fence");

	D3D12_QUERY_HEAP_DESC c = {}; c.Type = D3D12_QUERY_HEAP_TYPE_TIMESTAMP; c.Count = TURNS * 2; ok(s.device->CreateQueryHeap(&c, IID_PPV_ARGS(&s.clocks)), "timer");
	D3D12_HEAP_PROPERTIES back = {}; back.Type = D3D12_HEAP_TYPE_READBACK;
	D3D12_RESOURCE_DESC b = {}; b.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER; b.Width = TURNS * 16; b.Height = 1; b.DepthOrArraySize = 1; b.MipLevels = 1; b.SampleDesc.Count = 1; b.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
	ok(s.device->CreateCommittedResource(&back, D3D12_HEAP_FLAG_NONE, &b, D3D12_RESOURCE_STATE_COPY_DEST, nullptr, IID_PPV_ARGS(&s.times)), "timer");

	ffxCreateBackendDX12Desc backend = {}; backend.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12; backend.device = s.device.Get();
	ffxCreateContextDescDenoiser d = {}; d.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_DENOISER; d.header.pNext = &backend.header;
	d.version = FFX_DENOISER_VERSION; d.maxRenderSize = { (uint32_t)w, (uint32_t)h }; d.signalFlags = FFX_DENOISER_SIGNAL_INDIRECT_SPECULAR;
	const ffxReturnCode_t r = s.create(&s.context, &d.header, nullptr);
	if (r != FFX_API_RETURN_OK) { s.context = nullptr; throw Failure{"AMD's denoiser refused to start (" + std::to_string(r) + ")"}; }
}

// Only once OpenGL has let go: AMD's driver crashes at the first signal when the fence's handle is closed earlier.
static void closeHandles(void* self) {
	RrShared& h = ((Rr*)self)->handles;
	for (void*& i : h.images) if (i) { CloseHandle(i); i = nullptr; }
	if (h.fence) { CloseHandle(h.fence); h.fence = nullptr; }
}

void* rrOpen(const RrOpen* o) {
	Rr* s = new Rr(); memset(o->out, 0, sizeof *o->out);
	try { start(*s, o->card, o->folder, o->w, o->h, &s->handles); *o->out = s->handles; return s; }
	catch (const Failure& f) { snprintf(o->error, o->room, "%s", f.what.c_str()); }
	closeHandles(s); delete s; return nullptr;
}

static void change(ID3D12GraphicsCommandList* l, Rr& s, bool back) {
	D3D12_RESOURCE_BARRIER b[RR_COUNT] = {};
	for (int i = 0; i < RR_COUNT; i++) {
		const D3D12_RESOURCE_STATES use = i == RR_CLEAN ? D3D12_RESOURCE_STATE_UNORDERED_ACCESS : D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE;
		b[i].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION; b[i].Transition.pResource = s.images[i].Get(); b[i].Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
		b[i].Transition.StateBefore = back ? use : D3D12_RESOURCE_STATE_COMMON; b[i].Transition.StateAfter = back ? D3D12_RESOURCE_STATE_COMMON : use;
	}
	l->ResourceBarrier(RR_COUNT, b);
}

// 0 when all went well. The fence always reaches f->signal once this queue is there, so that OpenGL never waits for good.
int rrRun(void* self, RrFrame* f) {
	Rr& s = *(Rr*)self; const int at = s.turn; Turn& t = s.turns[at]; s.turn = (at + 1) % TURNS;
	int result = 0;
	if (t.done && s.own->GetCompletedValue() < t.done) { s.own->SetEventOnCompletion(t.done, s.event); if (WaitForSingleObject(s.event, 2000) != WAIT_OBJECT_0) result = -1; }
	if (!result && t.done) {
		UINT64* p = nullptr; D3D12_RANGE range = { (SIZE_T)at * 16, (SIZE_T)at * 16 + 16 }, none = {};
		if (SUCCEEDED(s.times->Map(0, &range, (void**)&p))) { s.ms = (double)(p[at * 2 + 1] - p[at * 2]) * 1000.0 / (double)s.frequency; s.times->Unmap(0, &none); }
	}
	if (!result) {
		t.memory->Reset(); s.list->Reset(t.memory.Get(), nullptr);
		s.list->EndQuery(s.clocks.Get(), D3D12_QUERY_TYPE_TIMESTAMP, at * 2);
		change(s.list.Get(), s, false);
		auto in = [&](int i) { return ffxApiGetResourceDX12(s.images[i].Get(), FFX_API_RESOURCE_STATE_COMPUTE_READ); };
		ffxDispatchDescDenoiserIndirectSpecular spec = {}; spec.header.type = FFX_API_DISPATCH_DESC_TYPE_DENOISER_INDIRECT_SPECULAR;
		spec.signal.input = in(RR_NOISY); spec.signal.output = ffxApiGetResourceDX12(s.images[RR_CLEAN].Get(), FFX_API_RESOURCE_STATE_UNORDERED_ACCESS, FFX_API_RESOURCE_USAGE_UAV);
		ffxDispatchDescDenoiser d = {}; d.header.type = FFX_API_DISPATCH_DESC_TYPE_DENOISER; d.header.pNext = &spec.header;
		d.commandList = s.list.Get(); d.linearDepth = in(RR_DEPTH); d.motionVectors = in(RR_MOTION); d.normals = in(RR_NORMALS); d.specularAlbedo = in(RR_ALBEDO);
		d.motionVectorScale = { 1, 1, 1 }; d.cameraPositionDelta = { f->delta[0], f->delta[1], f->delta[2] };
		static_assert(sizeof d.view == 64, "matrix"); memcpy(&d.view, f->view, 64); memcpy(&d.projection, f->projection, 64);
		d.linearDepthBounds = { f->nearest, f->farthest }; d.renderSize = { (uint32_t)s.w, (uint32_t)s.h }; d.frameIndex = f->index;
		d.flags = FFX_DENOISER_DISPATCH_NON_ENCODED_ALBEDO | (f->reset ? FFX_DENOISER_DISPATCH_RESET : 0);
		result = (int)s.dispatch(&s.context, &d.header);
		change(s.list.Get(), s, true);
		s.list->EndQuery(s.clocks.Get(), D3D12_QUERY_TYPE_TIMESTAMP, at * 2 + 1);
		s.list->ResolveQueryData(s.clocks.Get(), D3D12_QUERY_TYPE_TIMESTAMP, at * 2, 2, s.times.Get(), at * 16);
		if (FAILED(s.list->Close()) && !result) result = -2;
	}
	s.queue->Wait(s.fence.Get(), f->wait);
	if (!result) { ID3D12CommandList* l = s.list.Get(); s.queue->ExecuteCommandLists(1, &l); }
	s.queue->Signal(s.fence.Get(), f->signal);
	t.done = ++s.count; s.queue->Signal(s.own.Get(), t.done);
	if (!result && FAILED(s.device->GetDeviceRemovedReason())) result = -3;
	f->ms = (float)s.ms;
	return result;
}
int rrKey(void* self, RrKey* k) {
	Rr& s = *(Rr*)self;
	ffxQueryDescDenoiserGetDefaultKeyValue q = {}; q.header.type = FFX_API_QUERY_DESC_TYPE_DENOISER_GET_DEFAULT_KEYVALUE; q.key = k->key; q.count = 1; q.data = &k->usual;
	const int r = (int)s.query(&s.context, &q.header);
	if (r || !k->set) return r;
	ffxConfigureDescDenoiserKeyValue c = {}; c.header.type = FFX_API_CONFIGURE_DESC_TYPE_DENOISER_KEYVALUE; c.key = k->key; c.count = 1; c.data = &k->value;
	return (int)s.configure(&s.context, &c.header);
}
void rrClose(void* self) { closeHandles(self); delete (Rr*)self; }
