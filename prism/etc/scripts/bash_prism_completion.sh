#!/bin/bash
_prismcomplete() {
	local cur prev MODELFILE PROPFILE curconst preconst CONSTANTS PARS SWITCHES
	COMPREPLY=()
	cur="${COMP_WORDS[COMP_CWORD]}"
	prev="${COMP_WORDS[COMP_CWORD-1]}"
	if [ "$prev" = -const ]; then
		MODELFILE=`echo $COMP_LINE | grep -E -o "[^ ]*[.]([psn]m|smg) " | sed "s/ ^//"`
		MODELFILE=`eval echo $MODELFILE`
		test -n "$MODELFILE"|| return 0;
		test -e $MODELFILE || return 0; 
		curconst=`echo $cur | sed "s/.*,\([^,]*\)$/\\1/"`
		preconst=`echo $cur | sed "s/[^,]*$//" | sed "s/.*[=]//"` 
		(echo $curconst | grep -q "=") && return 1;
		CONSTANTS=`grep "^[ \t]*const " $MODELFILE | sed "s/.*const[ ]*\([^=;]*\)[\=;].*/\\1/" | sed "s/[^ ]* \([^ ]*\)[ ]*/\\1=/"`
		COMPREPLY=( `compgen -W "$CONSTANTS" -- $curconst` )
		COMPREPLY=("${COMPREPLY[@]/
		return 0;
	fi;
	if [ "$prev" = -property ]; then
		PROPFILE=`echo $COMP_LINE | grep -E -o "[^ ]*[.](pctl|props)" | sed "s/ ^//"`
		PROPFILE=`eval echo $PROPFILE`
		test -n "$PROPFILE"|| return 0;
		test -e $PROPFILE || return 0; 
		SEQUENCE=`sed "s/\/\/.*//" $PROPFILE | grep "[a-z]" | awk '{print NR, " ", $0}' | sed "s/^[0-9]*[^\\"]*\\"\(.*\)\\":.*/\\1/" | sed "s/^\([0-9][0-9]*\).*$/\\1/"`
		COMPREPLY=( `compgen -W "$SEQUENCE" -- $cur` )
		COMPREPLY=("${COMPREPLY[@]/%/ }")
		return 0;
	fi;
	if [ "$prev" = -simmethod ]; then
		PARS="ci aci apmc sprt"
		COMPREPLY=( `compgen -W "$PARS" -- $cur` )
		COMPREPLY=("${COMPREPLY[@]/%/ }")
		return 0;
	fi;
	if [ "$prev" = -ptamethod ]; then
		PARS="games digital"
		COMPREPLY=( `compgen -W "$PARS" -- $cur` )
		COMPREPLY=("${COMPREPLY[@]/%/ }")
		return 0;
	fi;
	if [ "$prev" = -sccmethod ]; then
		PARS="xiebeerel lockstep sccfind"
		COMPREPLY=( `compgen -W "$PARS" -- $cur` )
		COMPREPLY=("${COMPREPLY[@]/%/ }")
		return 0;
	fi;
	if [[ $cur == -* ]] ; then
		SWITCHES="-noprob0 -noprob1 -help -version -pctl -property -const -steadystate -transient -simpath -nobuild -test -testall -importpepa -importtrans -importstates -importlabels -importinitdist -dtmc -ctmc -mdp -exportresults -exporttrans -exportstaterewards -exporttransrewards -exportrewards -exportstates -exportlabels -exportmatlab -exportmrmc -exportrows -exportordered -exportunordered -exporttransdot -exporttransdotstates -exportdot -exportbsccs -exportsteadystate -exporttransient -exportprism -exportprismconst -mtbdd -m -sparse -s -hybrid -h -ptamethod -power -jacobi -gaussseidel -bgaussseidel -pgaussseidel -bpgaussseidel -jor -sor -bsor -psor -bpsor -omega -relative -absolute -epsilon -maxiters -nopre -fair -nofair -fixdl -noprobchecks -zerorewardcheck -nossdetect -sccmethod -symm -aroptions -exportadv -exportadvmdp -verbose -extraddinfo -extrareachinfo -nocompact -sbl -sbmax -gsl -gsmax -cuddmaxmem -cuddepsilon -sim -simmethod -simsamples -simconf -simwidth -simapprox -simmanual -simvar -simmaxrwd -simpathlen"
		COMPREPLY=( `compgen -W "$SWITCHES" -- $cur` )
		COMPREPLY=("${COMPREPLY[@]/%/ }")
		return 0;
	fi;
	return 0;
}
complete -o nospace -F _prismcomplete -o default prism
