@echo off
title MineHost Bedrock - Liberar Portas Firewall Windows
setlocal

set "PORT=19132"
if not "%~1"=="" set "PORT=%~1"

net session >nul 2>&1
if errorlevel 1 goto need_admin

echo Liberando portas MineHost Bedrock no Firewall do Windows (Domain, Private e Public)...
netsh advfirewall firewall delete rule name="MineHost Bedrock UDP %PORT%" >nul 2>&1
netsh advfirewall firewall delete rule name="MineHost Bedrock TCP %PORT%" >nul 2>&1
netsh advfirewall firewall delete rule name="MineHost Bedrock LAN 7551 UDP" >nul 2>&1
netsh advfirewall firewall delete rule name="MineHost Bedrock WebRTC" >nul 2>&1

netsh advfirewall firewall add rule name="MineHost Bedrock UDP %PORT%" dir=in action=allow protocol=UDP localport=%PORT% profile=any
netsh advfirewall firewall add rule name="MineHost Bedrock TCP %PORT%" dir=in action=allow protocol=TCP localport=%PORT% profile=any
netsh advfirewall firewall add rule name="MineHost Bedrock LAN 7551 UDP" dir=in action=allow protocol=UDP localport=7551 profile=any
netsh advfirewall firewall add rule name="MineHost Bedrock WebRTC" dir=in action=allow protocol=UDP localport=29233-29234 profile=any
CheckNetIsolation LoopbackExempt -a -n="Microsoft.MinecraftUWP_8wekyb3d8bbwe" >nul 2>&1

echo.
echo [OK] Portas liberadas no Firewall do Windows para todos os perfis de rede!
echo  - UDP/TCP %PORT% (Proxy RakNet + NetherNet 1.26)
echo  - UDP 7551 (Descoberta automatica na aba Amigos/LAN)
echo  - UDP 29233-29234 (WebRTC ICE Mux)
echo.
if "%~2"=="--nopause" exit /b 0
pause
exit /b 0

:need_admin
echo Solicitando permissao de Administrador (UAC)...
powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath cmd.exe -ArgumentList '/c', '\"%~f0\" %PORT%' -Verb RunAs"
exit /b 0
