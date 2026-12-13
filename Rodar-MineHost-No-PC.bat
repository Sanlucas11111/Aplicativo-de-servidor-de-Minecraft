@echo off
title MineHost Bedrock - Painel Local no PC
setlocal

set "BASE=%~dp0"
set "ZIP=%BASE%dist\minehost-pc-windows-amd64.zip"
set "BIN_DIR=%BASE%pc-bin"
set "EXE=%BIN_DIR%\minehost-pc.exe"

if exist "%EXE%" goto ready
if not exist "%ZIP%" goto missing_zip

echo Extraindo motor Windows MineHost Bedrock pela primeira vez...
if not exist "%BIN_DIR%" mkdir "%BIN_DIR%"
tar.exe -xf "%ZIP%" -C "%BIN_DIR%"
if errorlevel 1 goto extract_fail

:ready
if /I "%~1"=="--check" goto check_ok
echo Iniciando painel local do MineHost Bedrock em http://127.0.0.1:8088 ...
"%EXE%" panel --data-dir "%BASE%pc-data" --addr 127.0.0.1:8088 --open-browser
if errorlevel 1 pause
goto :eof

:check_ok
echo [OK] Launcher pronto: "%EXE%"
exit /b 0

:missing_zip
echo [ERRO] Arquivo "%ZIP%" nao encontrado.
echo Baixe ou gere o projeto completo antes de executar este script.
if /I "%~1"=="--check" exit /b 1
pause
exit /b 1

:extract_fail
echo [ERRO] Falha ao extrair "%ZIP%".
if /I "%~1"=="--check" exit /b 1
pause
exit /b 1
