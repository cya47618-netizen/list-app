@echo off
setlocal
cd /d %~dp0

echo Checking build environment...
python -m pip --version >nul 2>nul
if errorlevel 1 (
  echo Python was not found. Install Python 3.10+ and enable Add python.exe to PATH.
  pause
  exit /b 1
)

echo Installing dependencies...
python -m pip install -r requirements.txt pyinstaller
if errorlevel 1 (
  echo Dependency installation failed.
  pause
  exit /b 1
)

echo Building the desktop application...
python -m PyInstaller --noconfirm --clean --onefile --windowed --name List --icon "assets\kit.ico" --add-data "web;web" --add-data "assets;assets" --add-data "version.txt;." list_app.py
if errorlevel 1 (
  echo Build failed. Review the PyInstaller error above.
  pause
  exit /b 1
)

set "EXE=%~dp0dist\List.exe"
if not exist "%EXE%" (
  echo Build output was not found: %EXE%
  pause
  exit /b 1
)

echo Creating desktop and Start Menu shortcuts...
powershell -NoProfile -ExecutionPolicy Bypass -File "create_shortcuts.ps1" -ExePath "%EXE%"
if errorlevel 1 (
  echo Shortcuts could not be created.
)

echo.
echo Build complete:
echo   Application: %EXE%
echo   Desktop shortcut: %USERPROFILE%\Desktop\List.lnk
echo   Start Menu shortcut: %APPDATA%\Microsoft\Windows\Start Menu\Programs\List.lnk
echo   Data: %LOCALAPPDATA%\List\data\state.json
pause
