import sys, numpy as np, soundfile as sf
x,sr=sf.read(sys.argv[1],dtype='int32'); x=(x>>16).astype(np.int64)[:sr*30]
bits=((x[:,0]^x[:,1]))&1
base=[44100,48000,64000,0]
rate=lambda c: 'sin dato' if c==31 else base[c>>3]<<(c&7)
def campo(s,a,n): return sum(int(bits[s+a+i])<<i for i in range(n))
MAGIC=0x11319207d5; reg=0; vistos=0
for i,b in enumerate(bits):
    reg=((reg>>1)|(int(b)<<39))
    if reg==MAGIC:
        s=i-39
        print('sincronia en cuadro',s,'| original',rate(campo(s,42,5)),'Hz | portadora',rate(campo(s,47,5)),'Hz | filtro',campo(s,52,5),'| bits render',campo(s,59,2),'| nivel aut',campo(s,69,4))
        vistos+=1
        if vistos>=3: break
