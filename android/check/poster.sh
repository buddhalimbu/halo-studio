# puts the code all around the virtual camera
D=$ANDROID_HOME/emulator/resources; cp out/code.png $D/code.png
p() { printf 'poster %s\nsize 1 1\nposition %s\nrotation %s\ndefault code.png\n\n' "$1" "$2" "$3"; }
{ p wall "0 0 -1.6" "0 0 0"; p table "0 0 1.6" "0 180 0"; p left "-1.6 0 0" "0 90 0"; p right "1.6 0 0" "0 -90 0"; } > $D/Toren1BD.posters; cat $D/Toren1BD.posters
