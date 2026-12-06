import sys, os, io, numpy as np, soundfile as sf, json
d=sys.argv[1]; cab=os.path.join(d,'cab')
nombres=open(os.path.join(d,'lista.txt'),encoding='utf-8').read().splitlines()
base=[44100,48000,64000,0]
tasa=lambda c: 0 if c==31 else base[c>>3]<<(c&7)
MAG=0x11319207d5
res=[]
for i,n in enumerate(nombres,1):
    f=os.path.join(cab,'%04d.flac'%i); r={'n':n}
    try:
        info=sf.info(f); r['sr']=info.samplerate; r['bits']=info.subtype
        sr=info.samplerate
        with sf.SoundFile(f) as s:
            x=s.read(frames=sr*20, dtype='int32', always_2d=True)
        r['seg']=len(x)/sr
        if x.shape[1]!=2: r['mqa']=False; res.append(r); continue
        v=(x[:,0]^x[:,1])>>8   # 24 bits
        enc=None
        for k in range(8,16):
            b=((v>>k)&1).astype(np.uint8)
            reg=0
            for j in range(len(b)):
                reg=(reg>>1)|(int(b[j])<<39)
                if reg==MAG: enc=(k,j-39,b); break
            if enc: break
        if not enc: r['mqa']=False
        else:
            k,s0,b=enc
            c=lambda o,nb: sum(int(b[s0+o+t])<<t for t in range(nb)) if s0+o+nb<=len(b) else -1
            items=c(73,7); tipos=[c(80+8*items+8*t,8) for t in range(min(items,12))]
            r.update(mqa=True,bit=k,orig=tasa(c(42,5)),port=tasa(c(47,5)),filtro=c(52,5),aut=c(69,4),items=items,tipos=tipos,plegado=any(t in (1,2) for t in tipos))
        # agudos: energía 15–21 kHz respecto al total (de 3 s a 18 s)
        y=x[sr*3:sr*18].astype(np.float64).mean(axis=1)/2**31
        if len(y)>8192:
            w=np.hanning(8192); P=np.zeros(4097)
            for o in range(0,len(y)-8192,4096): P+=np.abs(np.fft.rfft(y[o:o+8192]*w))**2
            fq=np.arange(4097)*sr/8192
            r['agudos_db']=float(10*np.log10(P[(fq>=15000)&(fq<21000)].sum()/P[(fq>=20)].sum()+1e-30))
            r['nivel_db']=float(10*np.log10(np.mean(y**2)+1e-30))
    except Exception as e:
        r['error']=str(e)[:80]
    res.append(r)
    if i%100==0: print('analizadas',i, flush=True)
json.dump(res,open(os.path.join(d,'analisis.json'),'w',encoding='utf-8'),ensure_ascii=False,indent=0)
from collections import Counter
mq=[r for r in res if r.get('mqa')]
print('total',len(res),'MQA',len(mq),'no MQA',sum(1 for r in res if r.get('mqa') is False),'errores',sum(1 for r in res if 'error' in r))
print('formatos',Counter((r.get('sr'),r.get('bits')) for r in res))
print('master original',Counter(r['orig'] for r in mq))
print('plegado',sum(r['plegado'] for r in mq),'| filtros',Counter(r['filtro'] for r in mq),'| autenticacion',Counter(r['aut'] for r in mq))
for r in res:
    if 'error' in r: print('ERROR',r['n'],r['error'])
