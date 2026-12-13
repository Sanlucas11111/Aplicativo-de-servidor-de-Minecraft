@echo off
chcp 65001 >nul
title MineHost Bedrock — Painel Local no PC
setlocal enabledelayedexpansion

set "BASE=%~dp0"
set "ZIP=%BASE%dist\minehost-pc-windows-amd64.zip"
set "BIN_DIR=%BASE%pc-bin"
set "EXE=%BIN_DIR%\minehost-pc.exe"

if not exist "%EXE%" (
    if not exist "%ZIP%" (
        echo [ERRO] Arquivo %ZIP% não encontrado.
        echo Baixe ou gere o projeto completo antes de executar este script.
        pause
        exit /b 1
    )
    echo Extraindo motor Windows MineHost Bedrock pela primeira vez...
    mkdir "%BIN_DIR%" 2>nul
    tar.exe -xf "%ZIP%" -C "%BIN_DIR%"
    if errorlevel 1 (
        echo [ERRO] Falha ao extrair %ZIP%.
        pause
        exit /b 1
    )
)

echo Iniciando painel local do MineHost Bedrock em http://127.0.0.1:8088 ...
"%EXE%" panel --data-dir "%BASE%pc-data" --addr 127.0.0.1:8088 --open-browser
pause
