@echo off
echo ================================================
echo   Korangi Ambulance System v5 - NO extra JARs!
echo ================================================

if not exist out mkdir out

echo Compiling...
javac src/*.java -d out

if %errorlevel% neq 0 (
    echo ERROR: Compilation failed!
    pause
    exit /b 1
)

echo Compilation OK!
echo Starting...
java -cp out AmbulanceApp
pause
