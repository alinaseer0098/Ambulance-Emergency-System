#!/bin/bash
mkdir -p out
echo "Compiling..."
javac src/*.java -d out
if [ $? -ne 0 ]; then echo "Compilation failed!"; exit 1; fi
echo "Starting..."
java -cp out AmbulanceApp
