#!/bin/bash

DETECT_JAVAC=`which javac`
if [ -f "$DETECT_JAVAC" ]; then
  DETECT_JAVAC_DIR=`dirname "$DETECT_JAVAC"`
  DETECT_JAVAC_EXE=`basename "$DETECT_JAVAC"`
  cd "$DETECT_JAVAC_DIR"
  while [ -h ./"$DETECT_JAVAC_EXE" ]; do
	DETECT_JAVAC=`readlink ./javac`
	DETECT_JAVAC_DIR=`dirname "$DETECT_JAVAC"`
	DETECT_JAVAC_EXE=`basename "$DETECT_JAVAC"`
	cd "$DETECT_JAVAC_DIR"
	DETECT_JAVAC_DIR=`pwd`
  done
  echo "$DETECT_JAVAC_DIR"/"$DETECT_JAVAC_EXE"
fi
