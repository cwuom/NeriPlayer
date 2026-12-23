"""把人声分离网络写成 Core ML 的结构，存成应用里的 Resources/VocalNetwork.plist。

  <装了 coremltools 9 的 python> tools/vocal-network.py nvs-p-v5-f16.gguf app/NeriPlayer/Resources/VocalNetwork.plist

应用包里只有结构、位置编码表和一份拼装配方，没有权重。权重是 NeriPlayer 发布页上那份公开的 GGUF，
由应用下载、核对校验值，再照配方在手机上拼成模型。

网络和安卓用的是同一个（nvs/pooled.py 的 PooledDeploy），只是换成神经网络芯片吃得下的写法：
全部是四维张量和 1x1 卷积；归一化用 layer_norm；开头的局部注意力逐块切开算，
把块并进批次的写法（batch 156）会让芯片的编译器整个放弃，退回处理器慢几十倍。
"""
import struct, sys
import numpy as np
import coremltools as ct
from coremltools.converters.mil import Builder as mb
from coremltools.converters.mil.mil import types

from network_recipe import COPY, HALVE, save

def read(path):
    """返回 (参数, {名字: (数组, 文件里的绝对位置)})"""
    f=open(path,'rb'); d=np.memmap(path,np.uint8,'r')
    assert f.read(4)==b'GGUF'
    ver,nt,nk=struct.unpack('<IQQ',f.read(20))
    s=lambda: f.read(struct.unpack('<Q',f.read(8))[0]).decode()
    kv={}
    for _ in range(nk):
        k=s(); t,=struct.unpack('<I',f.read(4))
        kv[k]=s() if t==8 else struct.unpack('<i',f.read(4))[0]
    infos=[]
    for _ in range(nt):
        n=s(); r,=struct.unpack('<I',f.read(4)); shape=struct.unpack(f'<{r}Q',f.read(8*r)); t,at=struct.unpack('<IQ',f.read(12)); infos.append((n,shape[::-1],t,at))
    base=(f.tell()+31)//32*32
    out={}
    for n,shape,t,at in infos:
        ty={0:np.float32,1:np.float16,26:np.int32}[t]; c=int(np.prod(shape))
        out[n]=(np.frombuffer(d,ty,c,base+at).reshape(shape),base+at)
    return kv,out

F16=np.float16
class Sep:
    def __init__(s,path,slab=13,norm='ln',gelu='TANH_APPROXIMATION'):
        s.kv,t=read(path); s.t={k:v[0] for k,v in t.items()}; s.slab=slab; s.norm_kind=norm; s.gelu=gelu
        s.T=s.kv['nvs.frames']; s.D=s.kv['nvs.dim']; s.bands=s.kv['nvs.bands']; s.first=s.kv['nvs.first']; s.dh=s.kv['nvs.head_dim']; s.local=s.kv['nvs.local']
        s.merged=s.first+(s.bands-s.first)//2; s.ranges=s.t['ranges'].tolist(); s.width=sum(4*(b-a) for a,b in s.ranges)
        s.c={}
    def const(s,name,make):
        if name not in s.c: s.c[name]=mb.const(val=make(),name=name.replace('.','_'))
        return s.c[name]
    def lin(s,n,x,name=None):
        w=s.t[n+'.w']; W=s.const(n+'.w',lambda:np.ascontiguousarray(w).astype(F16).reshape(*w.shape,1,1))
        b=s.t.get(n+'.b')
        kw={} if b is None else {'bias':s.const(n+'.b',lambda:b.astype(F16))}
        return mb.conv(x=x,weight=W,pad_type='valid',**kw)
    def norm(s,n,x):
        g=s.const(n,lambda:s.t[n].astype(F16).reshape(1,-1,1,1))
        if s.norm_kind=='ln':
            y=mb.concat(values=[x,mb.mul(x=x,y=F16(-1))],axis=1)
            y=mb.layer_norm(x=y,axes=[1],epsilon=F16(6e-8))
            y=mb.slice_by_size(x=y,begin=[0,0,0,0],size=[1,s.D,x.shape[2],x.shape[3]])
        else:
            y=mb.mul(x=x,y=mb.rsqrt(x=mb.reduce_mean(x=mb.mul(x=x,y=x),axes=[1],keep_dims=True),epsilon=F16(6e-8)))
        return mb.mul(x=y,y=g)
    def angles(s,name,n):
        pos=s.t[f'pos.{n}'].astype(np.float64)*(0.5 if n==s.merged else 1.0)
        d=s.dh//2; f=10000.0**(-np.arange(d)/d)/s.t[name+'.rope'].astype(np.float64)
        a=pos[:,None]*f[None]
        return (s.const(f'{name}.cos',lambda:np.cos(a).astype(F16)[None,None]),s.const(f'{name}.sin',lambda:np.sin(a).astype(F16)[None,None]))
    def rot(s,x,cs):
        a,b=mb.split(x=x,num_splits=2,axis=3); c,n=cs
        return mb.concat(values=[mb.sub(x=mb.mul(x=a,y=c),y=mb.mul(x=b,y=n)),mb.add(x=mb.mul(x=a,y=n),y=mb.mul(x=b,y=c))],axis=3)
    def attend(s,q,k,v,mask=None):
        a=mb.matmul(x=q,y=k,transpose_y=True)
        if mask is not None: a=mb.add(x=a,y=mask)
        return mb.matmul(x=mb.softmax(x=a,axis=-1),y=v)
    def attn(s,n,x,axis,local=False):
        """axis: 2 沿时间，3 沿频带"""
        _,_,T,K=x.shape; x=s.norm(n+'.n1',x); h=s.t[n+'.gate.w'].shape[0]; dh=s.dh
        perm=[0,3,2,1] if axis==2 else [0,2,3,1]; L,O=(T,K) if axis==2 else (K,T)
        heads=lambda z:mb.transpose(x=mb.reshape(x=z,shape=[h,dh,T,K]),perm=perm)     # [h, 其他, 序列, dh]
        cs=s.angles(n,L)
        q,k,v=s.rot(heads(s.lin(n+'.q',x)),cs),s.rot(heads(s.lin(n+'.k',x)),cs),heads(s.lin(n+'.v',x))
        if local:
            # 每 2r 帧一块，键取前后各 r 帧。切片比把块并进批次更合神经网络芯片的胃口
            r=s.local; b=2*r; B=T//b; ys=[]
            z=lambda t:mb.pad(x=t,pad=[0,0,0,0,r,r,0,0],mode='constant',constant_val=F16(0)); k,v=z(k),z(v)
            for i in range(B):
                cut=lambda t,at,c:mb.slice_by_size(x=t,begin=[0,0,at,0],size=[h,K,c,dh])
                kind='head' if i==0 else 'tail' if i==B-1 else 'mid'
                ys.append(s.attend(cut(q,i*b,b),cut(k,i*b,2*b),cut(v,i*b,2*b),s.const('mask.'+kind,lambda:s.mask(1)[:,i:i+1])))
            y=mb.concat(values=ys,axis=2)
        elif L*L*O>192*192*52 and s.slab<O:
            ys=[]
            for i in range(0,O,s.slab):
                c=min(s.slab,O-i); cut=lambda z:mb.slice_by_size(x=z,begin=[0,i,0,0],size=[h,c,L,dh])
                ys.append(s.attend(cut(q),cut(k),cut(v)))
            y=mb.concat(values=ys,axis=1)
        else: y=s.attend(q,k,v)
        y=mb.transpose(x=y,perm=[0,3,2,1] if axis==2 else [0,3,1,2])
        g=mb.reshape(x=mb.sigmoid(x=s.lin(n+'.gate',x)),shape=[h,1,T,K])
        return s.lin(n+'.out',mb.reshape(x=mb.mul(x=y,y=g),shape=[1,h*dh,T,K]))
    def mask(s,K):
        r=s.local; b=2*r; B=s.T//b
        q=(np.arange(B)[:,None]*b+np.arange(b)[None])[:,:,None]; p=(np.arange(B)[:,None]*b-r+np.arange(2*b)[None])[:,None,:]
        ok=(abs(q-p)<=r)&(p>=0)&(p<s.T)
        return np.tile(np.where(ok,0,-1e4).astype(F16),(K,1,1))[None]
    def block(s,n,x,axis,local=False):
        x=mb.add(x=x,y=s.attn(n,x,axis,local))
        f=s.lin(n+'.ffb',mb.gelu(x=s.lin(n+'.ffa',s.norm(n+'.n2',x)),mode=s.gelu))
        return s.norm(n+'.n3',mb.add(x=x,y=f))
    def halve(s,x): return mb.avg_pool(x=x,kernel_sizes=[2,1],strides=[2,1],pad_type='valid')
    def diff(s,x):
        w=s.const('half_diff',lambda:np.tile(np.array([[[0.5],[-0.5]]],F16)[None],(s.D,1,1,1)))
        return mb.conv(x=x,weight=w,strides=[2,1],pad_type='valid',groups=s.D)
    def pair(s,n,j,x): return s.block(f'{n}_b.{j}',s.block(f'{n}_t.{j}',x,2),3)
    def build(s,x):
        toks={}; at=0
        for i,(a,b) in enumerate(s.ranges):
            n=4*(b-a); toks[i]=s.lin(f'in.{i}',mb.slice_by_size(x=x,begin=[0,at,0,0],size=[1,n,s.T,1])); at+=n
        fine,coarse,rests=[],[],[]
        for start in range(0,s.merged,13):
            part=[]
            for k in range(start,min(start+13,s.merged)):
                if k<s.first: part.append(toks[k]); continue
                i=s.first+2*(k-s.first); u,v=toks[i],toks[i+1]
                fine.append(s.halve(mb.mul(x=mb.sub(x=u,y=v),y=F16(.5)))); part.append(mb.mul(x=mb.add(x=u,y=v),y=F16(.5)))
            m=mb.concat(values=part,axis=3)
            for j in (0,1):
                m=s.block(f'early.{j}',m,2,True); m=mb.add(x=m,y=s.lin(f'early_map.{j}',m))
            m=s.halve(m); coarse.append(s.halve(m)); rests.append(s.lin('detail',s.diff(m)))
        m4,rest=mb.concat(values=coarse,axis=3),mb.concat(values=rests,axis=3)
        fb=s.lin('detail',mb.concat(values=fine,axis=3))
        for j in (0,1): m4=mb.add(x=s.pair('mid',j,m4),y=s.lin(f'coarse.{j}',m4))
        h=mb.reshape(x=mb.concat(values=[mb.add(x=m4,y=rest),mb.sub(x=m4,y=rest)],axis=3),shape=[1,s.D,s.T//2,s.merged])
        for j in (0,1): h=s.pair('late',j,h)
        out=[]
        cut=lambda z,i:mb.slice_by_size(x=z,begin=[0,0,0,i],size=[1,s.D,s.T//2,1])
        for i in range(s.bands):
            if i<s.first: y=cut(h,i)
            else:
                j=(i-s.first)//2; u,v=cut(h,s.first+j),cut(fb,j); y=mb.add(x=u,y=v) if (i-s.first)%2==0 else mb.sub(x=u,y=v)
            y=mb.tanh(x=s.lin(f'mask.{i}.0',y)); y=s.lin(f'mask.{i}.3',mb.tanh(x=s.lin(f'mask.{i}.2',s.lin(f'mask.{i}.1',y))))
            a,b=mb.split(x=y,num_splits=2,axis=1); out.append(mb.mul(x=a,y=mb.sigmoid(x=b)))
        return mb.concat(values=out,axis=1,name='mask')


def main(source, target):
    net = Sep(source)
    _, tensors = read(source)
    known = {}
    for name, (a, at) in tensors.items():
        if a.dtype == np.float16: known.setdefault(a.tobytes(), (COPY, at, 0, 0))
        elif a.dtype == np.float32: known.setdefault(a.astype(F16).tobytes(), (HALVE, at, 0, 0))

    @mb.program(input_specs=[mb.TensorSpec(shape=(1, net.width, net.T, 1), dtype=types.fp16)], opset_version=ct.target.iOS18)
    def program(x): return net.build(x)

    save(program, 'mask', known, [source], target, {
        'bands': [int(v) for r in net.ranges for v in r],
        'gammas': [int(v) for i in range(net.bands) for v in (tensors[f'in.{i}.g'][1], tensors[f'in.{i}.g'][0].size)],
    })


if __name__ == '__main__':
    main(*sys.argv[1:3])
