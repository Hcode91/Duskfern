# SPDX-License-Identifier: GPL-2.0-only
"""Draws Duskfern's icon, logo and launcher background: a curled fern frond at dusk."""
import sys, os, math, io
import cairocffi as cairo
from PIL import Image
RES=sys.argv[1]
def img(sf):
    b=io.BytesIO(); sf.write_to_png(b); b.seek(0); return Image.open(b).convert('RGBA')
def spine(n=260):
    # stem rises, then curls into a spiral (fiddlehead)
    pts=[]
    for i in range(70):
        t=i/70; pts.append((0.375-0.042*t**1.3, 0.95-0.55*t))
    cx,cy,r0=0.545,0.40,0.215
    for i in range(n):
        t=i/(n-1); a=math.pi+0.03+t*2*math.pi*1.55; r=r0*(1-t)**0.85*0.98+0.012
        pts.append((cx+r*math.cos(a),cy+r*math.sin(a)))
    return pts
def frond(c,s,ox=0,oy=0,main=(0.49,0.80,0.63),leaf=(0.33,0.66,0.52),lw=0.052):
    P=[(ox+x*s,oy+y*s) for x,y in spine()]
    # leaflets outside the stem and curl
    for k in range(10,200,11):
        x0,y0=P[k-2]; x1,y1=P[k+2]; dx,dy=x1-x0,y1-y0; L=math.hypot(dx,dy) or 1
        f=k/200; ln=s*(0.135*(1-f)+0.035); nx,ny=dy/L,-dx/L
        for side in ((-1,1) if k<62 else (-1,)):
            nx2,ny2=nx*-side*-1,ny*-side*-1
            tx,ty=P[k][0]+(nx2*0.86+dx/L*0.5)*ln,P[k][1]+(ny2*0.86+dy/L*0.5)*ln
            mx,my=(P[k][0]+tx)/2,(P[k][1]+ty)/2; w=ln*0.30
            c.move_to(*P[k]); c.curve_to(mx-dx/L*w,my-dy/L*w,mx-dx/L*w*.6,my-dy/L*w*.6,tx,ty)
            c.curve_to(mx+dx/L*w,my+dy/L*w,mx+dx/L*w,my+dy/L*w,*P[k]); c.set_source_rgb(*leaf); c.fill()
    c.set_line_cap(cairo.LINE_CAP_ROUND); c.set_source_rgb(*main)
    N=len(P)
    for i in range(N-1):
        c.set_line_width(s*lw*(1-0.55*i/N)); c.move_to(*P[i]); c.line_to(*P[i+1]); c.stroke()
    x,y=P[-1]; c.arc(x,y,s*0.024,0,7); c.set_source_rgb(0.98,0.72,0.42); c.fill()
def emblem(px,pad):
    sf=cairo.ImageSurface(cairo.FORMAT_ARGB32,px,px); c=cairo.Context(sf); s=px*(1-2*pad); frond(c,s,px*pad+s*0.015,px*pad-s*0.06); return img(sf)
def dusk(w,h):
    sf=cairo.ImageSurface(cairo.FORMAT_ARGB32,w,h); c=cairo.Context(sf); g=cairo.LinearGradient(0,0,0,h)
    for o,r,gg,b in((0,.07,.05,.14),(.55,.19,.12,.28),(.85,.45,.22,.34),(1,.78,.42,.32)): g.add_color_stop_rgb(o,r,gg,b)
    c.set_source(g); c.paint(); return sf,c
def tile(px,round_):
    sf,c=dusk(px,px); im=img(sf); im.alpha_composite(emblem(px,.10))
    ms=cairo.ImageSurface(cairo.FORMAT_ARGB32,px,px); m=cairo.Context(ms); r=px/2 if round_ else px*.22
    for cx,cy,a in((px-r,r,-90),(px-r,px-r,0),(r,px-r,90),(r,r,180)): m.arc(cx,cy,r,math.radians(a),math.radians(a+90))
    m.fill(); im.putalpha(img(ms).getchannel('A')); return im
for d,px in dict(mdpi=48,hdpi=72,xhdpi=96,xxhdpi=144,xxxhdpi=192).items():
    f=f'{RES}/mipmap-{d}'; os.makedirs(f,exist_ok=True)
    tile(px,0).save(f+'/ic_launcher.png'); tile(px,1).save(f+'/ic_launcher_round.png'); emblem(int(px*2.25),.24).save(f+'/ic_launcher_foreground.png')
emblem(256,.03).save(f'{RES}/drawable-nodpi/duskfern_logo.png')
W,H=1920,1080; sf,c=dusk(W,H)
for x,s,a in((-60,900,.55),(1180,1050,.8),(620,620,.3)):
    c.push_group(); frond(c,s,x,H-s*.93,(.10,.13,.17),(.08,.11,.15)); c.pop_group_to_source(); c.paint_with_alpha(a)
img(sf).convert('RGB').save(f'{RES}/drawable/duskfern_bg.jpg',quality=86)
tile(512,0).save('/tmp/icon.png')
