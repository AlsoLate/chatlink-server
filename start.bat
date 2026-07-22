@echo off
chcp 65001 >nul
title ChatLink 聊天服务器

echo.
echo ========================================
echo   ChatLink 聊天服务器 v1.0.0
echo ========================================
echo.

REM 检查 Java 环境
java -version >nul 2>&1
if %errorlevel% neq 0 (
    echo [错误] 未找到 Java 运行环境，请安装 JDK 21 或更高版本
    pause
    exit /b 1
)

REM 设置默认端口
set PORT=25565

REM 解析命令行参数
:parse_args
if "%~1"=="" goto start_server
if /i "%~1"=="--port" (
    set PORT=%~2
    shift
    shift
    goto parse_args
)
if /i "%~1"=="-h" goto show_help
if /i "%~1"=="--help" goto show_help
shift
goto parse_args

:show_help
echo 用法: start.bat [--port 端口号]
echo.
echo 选项:
echo   --port 端口号    指定监听端口（默认 25565）
echo   -h, --help       显示此帮助
echo.
pause
exit /b 0

:start_server
echo 正在启动服务器...
echo 监听端口: %PORT%
echo.

REM 查找 jar 文件
set JAR_FILE=
for %%f in (chatlink-server-*.jar) do set JAR_FILE=%%f
if "%JAR_FILE%"=="" (
    for %%f in (build\libs\chatlink-server-*.jar) do set JAR_FILE=%%f
)
if "%JAR_FILE%"=="" (
    echo [错误] 未找到 jar 文件，请先运行 gradle build
    pause
    exit /b 1
)

echo 使用: %JAR_FILE%
echo.

java -jar "%JAR_FILE%" --port %PORT%

pause