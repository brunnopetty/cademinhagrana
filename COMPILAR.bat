@echo off
setlocal EnableExtensions EnableDelayedExpansion
cd /d "%~dp0"
title Cade Minha Grana? 2.4.3 - Compilador Android

echo.
echo ============================================================
echo   CADE MINHA GRANA? 2.4.3 - COMPILACAO (ATUALIZACAO)
echo ============================================================
echo.
echo  - Mesma assinatura (debug.keystore) e mesmo ID do app:
echo    o APK gerado ATUALIZA o app instalado, sem perder dados.
echo  - versionCode 30 (maior que o anterior, 29).
echo.

rem ---------- Java ----------
where java >nul 2>nul
if errorlevel 1 (
    if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "PATH=%JAVA_HOME%\bin;%PATH%"
)
where java >nul 2>nul
if errorlevel 1 (
    echo [ERRO] Java nao encontrado.
    echo Instale o JDK 17 ou superior ^(ex.: Eclipse Temurin^) e tente de novo.
    goto :erro
)

rem ---------- Android SDK ----------
if not defined ANDROID_HOME if defined ANDROID_SDK_ROOT set "ANDROID_HOME=%ANDROID_SDK_ROOT%"
if not defined ANDROID_HOME if exist "%LOCALAPPDATA%\Android\Sdk" set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
if not defined ANDROID_SDK_ROOT if defined ANDROID_HOME set "ANDROID_SDK_ROOT=%ANDROID_HOME%"

if not defined ANDROID_HOME (
    echo [ERRO] Android SDK nao localizado.
    echo Configure ANDROID_HOME para a pasta do SDK.
    echo Exemplo: C:\Users\SEU_USUARIO\AppData\Local\Android\Sdk
    goto :erro
)

rem Gera local.properties automaticamente (barras normais evitam erro de caminho)
if not exist "local.properties" (
    set "SDK_FWD=%ANDROID_HOME:\=/%"
    > "local.properties" echo sdk.dir=!SDK_FWD!
    echo [INFO] local.properties criado apontando para o SDK.
)

if not exist "gradlew.bat" (
    echo [ERRO] gradlew.bat nao encontrado. Extraia o ZIP completo antes de compilar.
    goto :erro
)

if not exist "debug.keystore" (
    echo [ERRO] debug.keystore nao encontrado. Sem ele a assinatura muda
    echo e o Android NAO deixa atualizar o app instalado.
    goto :erro
)

echo [INFO] Projeto: %CD%
echo [INFO] SDK:     %ANDROID_HOME%
echo [INFO] Compilando... a primeira vez pode baixar o Gradle e dependencias.
echo.

call "%~dp0gradlew.bat" :app:assembleOtimizado -PcmgParallelInstall=true --console=plain
if errorlevel 1 (
    echo.
    echo [ERRO] A compilacao falhou. Leia as mensagens acima.
    echo Dica: se o erro mencionar caminho/arquivo, mova a pasta para um
    echo caminho curto, por exemplo C:\CMG, e rode este arquivo de novo.
    goto :erro
)

set "APK=app\build\outputs\apk\otimizado\app-otimizado.apk"
if not exist "%APK%" (
    echo [ERRO] Gradle terminou, mas o APK esperado nao foi encontrado.
    goto :erro
)

set "FINAL_APK=%CD%\Cade_Minha_Grana_2.4.3.apk"
copy /y "%APK%" "%FINAL_APK%" >nul

echo.
echo ============================================================
echo   COMPILACAO CONCLUIDA COM SUCESSO!
echo ============================================================
echo APK: %FINAL_APK%
echo.

rem ---------- Instalacao opcional via USB ----------
set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if exist "%ADB%" (
    set "HAS_DEVICE="
    for /f "skip=1 tokens=1,2" %%a in ('call "%ADB%" devices') do (
        if "%%b"=="device" set "HAS_DEVICE=1"
    )
    if defined HAS_DEVICE (
        choice /c SN /n /m "Celular conectado detectado. Instalar/atualizar agora? [S/N] "
        if !errorlevel! equ 1 (
            "%ADB%" install -r "%FINAL_APK%"
            if errorlevel 1 (
                echo [AVISO] A instalacao falhou. Instale o APK manualmente no celular.
            ) else (
                echo [OK] App atualizado no celular, dados preservados.
            )
        )
    )
)

explorer /select,"%FINAL_APK%"
echo Copie o arquivo Cade_Minha_Grana_2.4.3.apk para o celular e toque
echo nele para ATUALIZAR o app (seus dados sao mantidos).
echo.
pause
exit /b 0

:erro
echo.
pause
exit /b 1
