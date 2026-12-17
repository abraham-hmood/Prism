@echo off
setlocal
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
for /f "usebackq tokens=*" %%i in (`"%VSWHERE%" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "VSROOT=%%i"
call "%VSROOT%\VC\Auxiliary\Build\vcvars64.bat" || exit /b 1
if not defined CUDA_PATH exit /b 1
if not defined PRISM_CUDART set "PRISM_CUDART=%CUDA_PATH%"
if not exist "%PRISM_CUDART%\lib\x64\cudart.lib" (
 echo Set PRISM_CUDART to the matching CUDA runtime SDK directory.
 exit /b 1
)
set "INCLUDE=%PRISM_CUDART%\include;%INCLUDE%"
set "LIB=%PRISM_CUDART%\lib\x64;%LIB%"
set "PATH=%PRISM_CUDART%\bin\x64;%PATH%"
if not defined CUDAARCHS set "CUDAARCHS=native"
cmake -S "%~dp0src\main\cpp\gguf" -B "%~1" -G Ninja -DCMAKE_BUILD_TYPE=Release "-DPRISM_JAVA_HOME=%~2" -DGGML_CUDA=ON -DGGML_CUDA_GRAPHS=ON "-DCMAKE_CUDA_FLAGS=-I%PRISM_CUDART%\include" "-DCMAKE_CUDA_ARCHITECTURES=%CUDAARCHS%" "-DCUDA_CUDART=%PRISM_CUDART%\lib\x64\cudart.lib" "-DCMAKE_LIBRARY_PATH=%PRISM_CUDART%\lib\x64;%CUDA_PATH%\lib\x64" || exit /b 1
cmake --build "%~1" --target ggml-cuda --parallel 4
