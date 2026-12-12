"""Revisa que ControlFlow.apk esté firmado con la clave de siempre (si cambia, Android no deja actualizar)."""
import struct, sys, hashlib
d = open(sys.argv[1],'rb').read()
# find EOCD
i = d.rfind(b'PK\x05\x06')
cd_off = struct.unpack('<I', d[i+16:i+20])[0]
assert d[cd_off-16:cd_off] == b'APK Sig Block 42'
size = struct.unpack('<Q', d[cd_off-24:cd_off-16])[0]
start = cd_off - size - 8
p = start + 8
end = cd_off - 24
def lp(b, o):
    n = struct.unpack('<I', b[o:o+4])[0]; return b[o+4:o+4+n], o+4+n
while p < end:
    ln, idv = struct.unpack('<QI', d[p:p+12]); val = d[p+12:p+8+ln]
    if idv in (0x7109871a, 0xf05368c0):
        signers,_ = lp(val,0); s,_ = lp(signers,0); sd,_ = lp(s,0)
        digests, o = lp(sd,0); certs, o = lp(sd,o); c,_ = lp(certs,0)
        got = hashlib.sha256(c).hexdigest()
        print("Huella de la firma:", got)
        if got != sys.argv[2].lower():
            sys.exit("La firma NO es la de siempre. No se publica: Android no dejaria actualizar Control Flow.")
        sys.exit(0)
    p += 8 + ln
sys.exit("No encontre la firma en el APK.")
