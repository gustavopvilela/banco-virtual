@echo off
rem Inicia um componente do banco no Windows (equivalente ao banco.sh).
rem uso: banco.bat ^<nomes^|dados^|controle^|gateway^|cliente^> [replica]
rem O segundo argumento, se houver, e o numero da replica (substitui REPLICA).
rem Variaveis opcionais, como no banco.sh: REPLICA, QUORUM (e NOMES e IP, que o programa descobre sozinho).
setlocal
cd /d "%~dp0"
set "JAR=target\banco-virtual.jar"
if not exist "%JAR%" (
    call mvnw.cmd -q clean package || exit /b 1
)
if not "%~2"=="" set "REPLICA=%~2"
if "%REPLICA%"=="" set "REPLICA=1"
if "%QUORUM%"=="" set "QUORUM=2"
set "REDE="
if not "%IP%"=="" set "REDE=-Djava.rmi.server.hostname=%IP% -Djgroups.bind_addr=%IP%"
java -Djava.net.preferIPv4Stack=true "-Dbanco.nomes=%NOMES%" -Dbanco.replica=%REPLICA% -Dbanco.quorum=%QUORUM% %REDE% -jar "%JAR%" %1
