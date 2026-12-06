import sys, struct, numpy as np, soundfile as sf
f=sys.argv[1]; b=open(f,'rb').read(2_000_000)
p=4
while True:
    h=b[p]; t=h&127; n=int.from_bytes(b[p+1:p+4],'big'); d=b[p+4:p+4+n]
    if t==4:
        vl=struct.unpack('<I',d[:4])[0]; print('vendor',d[4:4+vl]); q=4+vl; c=struct.unpack('<I',d[q:q+4])[0]; q+=4
        for i in range(c):
            l=struct.unpack('<I',d[q:q+4])[0]; print(' ',d[q+4:q+4+l].decode('utf8','replace')[:120]); q+=4+l
    else: print('bloque',t,n)
    p+=4+n
    if h&128: break
x,sr=sf.read(f,dtype='int32'); x=(x>>16).astype(np.int64)  # 16 bits
x=x[:sr*20]
MAGIC=0xbe0498c88
for pos in range(16):
    bits=((x[:,0]^x[:,1])>>pos)&1
    buf=0; hits=0; first=None
    for i,v in enumerate(bits):
        buf=((buf<<1)|int(v))&0xFFFFFFFFF
        if buf==MAGIC:
            hits+=1
            if first is None: first=i
    if hits: print('pos',pos,'sincronias',hits,'primera',first)
print('fin')
