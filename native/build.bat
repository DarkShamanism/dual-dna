@echo off
rem Builds the Ray Regeneration bridge into the mod's resources, and its stand-alone test into native\out.
cd /d "%~dp0"
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
if not exist out mkdir out
cl /nologo /O2 /MT /W3 /EHsc /std:c++17 /LD /Fo:out\ raygen.cpp /Fe:out\dualrdna_raygen.dll /link d3d12.lib dxgi.lib || exit /b 1
cl /nologo /O2 /MT /W3 /EHsc /std:c++17 /Fo:out\ test.cpp /Fe:out\test.exe /link out\dualrdna_raygen.lib || exit /b 1
copy /y out\dualrdna_raygen.dll ..\src\client\resources\fsr\ >nul
