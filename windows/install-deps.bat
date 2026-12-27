@echo off
chcp 65001 >nul
cd /d %~dp0
rem 一次性安装 List 运行依赖（pywebview）
python -m pip --version >nul 2>nul
if %errorlevel% neq 0 (
  echo 没找到 Python，请先到 python.org 安装 Python 3.10+，勾选 Add python.exe to PATH
  pause
  exit /b 1
)
python -m pip install -r requirements.txt
echo.
echo 依赖安装完成，双击 run.bat 即可启动 List
pause
