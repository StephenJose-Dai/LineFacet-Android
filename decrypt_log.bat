@echo off
chcp 65001 >nul
if "%~1"=="" (echo Drag a .nllog file onto this file. & pause & exit /b 1)
python "%~dp0tools\logs.py" decrypt "%~f1"
pause
