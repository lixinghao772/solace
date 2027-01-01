@echo off
chcp 65001 >nul
cd /d "%~dp0"
python voice_server.py --mock --port 8765
pause
