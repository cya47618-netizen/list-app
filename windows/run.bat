@echo off
chcp 65001 >nul
cd /d %~dp0
if exist "%~dp0dist\List.exe" (
  start "" "%~dp0dist\List.exe"
  exit /b 0
)
rem 双击运行 List（网页套壳版，需 Python 3.10+ 和 pywebview）
where pythonw >nul 2>nul
if %errorlevel% neq 0 (
  echo 没找到 Python，请先到 python.org 安装 Python 3.10+，勾选 Add python.exe to PATH
  pause
  exit /b 1
)
python -c "import webview" >nul 2>nul
if %errorlevel% neq 0 (
  echo 还没装 pywebview，正在自动安装（只需一次）...
  python -m pip install -r requirements.txt
)
start "" pythonw list_app.py
