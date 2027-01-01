@echo off
chcp 65001 >nul
cd /d "%~dp0"
python studio.py --port 8765
if errorlevel 1 (
  py -3 studio.py --port 8765
)
pause
