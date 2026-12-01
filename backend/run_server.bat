@echo off
title PureShrink Hybrid Compression Server
cd /d "%~dp0"
echo Starting PureShrink Server on port 8787...
"C:\Users\hahkh\AppData\Local\Programs\Python\Python311\python.exe" server.py
pause
