#!/usr/bin/env bash
# Menulis file kunci dari KEYSTORE_BASE64 ke $1, memeriksanya, lalu menaruh alias di GITHUB_OUTPUT.
# Isi kunci dan password tidak pernah dicetak.
set -u
FILE="$1"; umask 077
gagal() { echo "::error::$1"; exit 1; }
[ -n "${KAI_STORE_PASSWORD:-}" ] || gagal "Secret KEYSTORE_PASSWORD belum diisi."
printf '%s' "$KEYSTORE_BASE64" | tr -d ' \r\n\t' | sed 's/^data:[^,]*,//' > "$FILE.txt"
chars=$(stat -c %s "$FILE.txt")
base64 -d "$FILE.txt" > "$FILE" 2>/dev/null || { rm -f "$FILE.txt"; gagal "KEYSTORE_BASE64 bukan teks base64 yang utuh ($chars huruf)."; }
rm -f "$FILE.txt"
size=$(stat -c %s "$FILE"); magic=$(head -c 4 "$FILE" | od -An -tx1 | tr -d ' \n')
echo "Teks base64 $chars huruf, file $size byte."
case "$magic" in
  2d2d2d2d) gagal "Isinya file PEM, bukan keystore (.jks/.keystore/.p12)." ;;
  504b0304) gagal "Isinya file zip. Ekstrak dulu, lalu ubah file kunci di dalamnya menjadi base64." ;;
  4d494*|2f75332b) gagal "Teksnya diubah ke base64 dua kali." ;;
  3082*) want=$((16#${magic:4:4} + 4))
    [ "$size" -ge "$want" ] || gagal "Teks base64 terpotong: file seharusnya $want byte, yang tersimpan $size byte." ;;
  feedfeed|cececece|30*) ;;
  *) gagal "KEYSTORE_BASE64 bukan isi file keystore ($size byte)." ;;
esac
out="$(keytool -J-Duser.language=en -list -v -keystore "$FILE" -storepass:env KAI_STORE_PASSWORD 2>&1 < /dev/null)" || {
  grep -qi "password" <<< "$out" && gagal "File kunci utuh, tetapi KEYSTORE_PASSWORD salah (periksa huruf besar dan spasi)."
  gagal "File kunci tidak bisa dibuka: $(grep -i 'error' <<< "$out" | head -1)"
}
alias="${KAI_KEY_ALIAS:-}"
[ -n "$alias" ] || alias="$(awk '/^Alias name: /{a=substr($0,13)} /^Entry type: PrivateKeyEntry/{print a; exit}' <<< "$out")"
[ -n "$alias" ] || gagal "File kunci tidak berisi kunci privat."
echo "Kunci rilis terbaca."
echo "alias=$alias" >> "$GITHUB_OUTPUT"
