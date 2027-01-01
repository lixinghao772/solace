import struct, zlib, sys, re
def load(p):
    data = open(p, "rb").read()
    pos = 8; idat = b""; w=h=ct=0
    while pos < len(data):
        ln, = struct.unpack(">I", data[pos:pos+4]); typ = data[pos+4:pos+8]
        chunk = data[pos+8:pos+8+ln]; pos += 12+ln
        if typ == b"IHDR": w,h,bd,ct = struct.unpack(">IIBB", chunk[:10])
        elif typ == b"IDAT": idat += chunk
    raw = zlib.decompress(idat)
    bpp = 4 if ct==6 else 3; stride = w*bpp
    rows = bytearray(h*stride); i = 0
    for y in range(h):
        f = raw[i]; i += 1
        line = bytearray(raw[i:i+stride]); i += stride
        prev = rows[(y-1)*stride:y*stride] if y>0 else bytearray(stride)
        for x in range(stride):
            a = line[x-bpp] if x>=bpp else 0
            b = prev[x]; c = prev[x-bpp] if x>=bpp else 0
            if f==1: line[x]=(line[x]+a)&255
            elif f==2: line[x]=(line[x]+b)&255
            elif f==3: line[x]=(line[x]+(a+b)//2)&255
            elif f==4:
                pp=a+b-c; pa=abs(pp-a); pb=abs(pp-b); pc=abs(pp-c)
                pr = a if (pa<=pb and pa<=pc) else (b if pb<=pc else c)
                line[x]=(line[x]+pr)&255
        rows[y*stride:(y+1)*stride] = line
    return w,h,bpp,rows
def save(p,w,h,bpp,rows):
    out = b"\x89PNG\r\n\x1a\n"
    def ch(t,d):
        return struct.pack(">I",len(d))+t+d+struct.pack(">I",zlib.crc32(t+d)&0xffffffff)
    out += ch(b"IHDR", struct.pack(">IIBBBBB",w,h,8,6 if bpp==4 else 2,0,0,0))
    raw = bytearray()
    for y in range(h):
        raw.append(0); raw.extend(rows[y*w*bpp:(y+1)*w*bpp])
    out += ch(b"IDAT", zlib.compress(bytes(raw), 6)) + ch(b"IEND", b"")
    open(p,"wb").write(out)
if __name__ == "__main__":
    src,dst,x1,y1,x2,y2 = sys.argv[1],sys.argv[2],*map(int,sys.argv[3:7])
    w,h,bpp,rows = load(src)
    out = bytearray()
    for y in range(y1,y2):
        out.extend(rows[y*w*bpp + x1*bpp : y*w*bpp + x2*bpp])
    save(dst,x2-x1,y2-y1,bpp,out)
