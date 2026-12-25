// ---------- numbers ----------
const W=1920,H=1080,PI=Math.PI,sin=Math.sin,cos=Math.cos;
const cl=(x,a=0,b=1)=>Math.min(b,Math.max(a,x)),lp=(a,b,k)=>a+(b-a)*k,pr=(t,a,d)=>cl((t-a)/d);
const eo=x=>1-(1-x)**3,ei=x=>x**3,io=x=>x<.5?4*x**3:1-(-2*x+2)**3/2,bk=x=>x<=0?0:x>=1?1:1+2.7*(x-1)**3+1.7*(x-1)**2;
const E=(t,a,d=.5)=>eo(pr(t,a,d)),IO=(t,a,d=.8)=>io(pr(t,a,d)),pop=(t,a,d=.4)=>bk(pr(t,a,d)),on=(t,a,b=1e9)=>t>=a&&t<b;
const rnd=n=>{const x=sin(n*127.1+311.7)*43758.5453;return x-Math.floor(x)};
const wig=(t,f=1,p=0)=>sin(t*f*2*PI+p);
// ---------- colour: cyan is always the server, green is always the preview, coral is always the delay ----------
const INK='#10131A',WH='#F8F7F3',SRV='#22D3EE',PRE='#34D399',BAD='#FB5E5E',AMB='#FBBF24',MUST='#E0A11B',RED='#C0302E';
// ---------- svg ----------
let uid=0;
const g=(c,tr='',o)=>`<g${tr?` transform="${tr}"`:''}${o!=null&&o<1?` opacity="${cl(o).toFixed(3)}"`:''}>${c}</g>`;
const at=(x,y,s,c,r=0,o)=>g(c,`translate(${x.toFixed(2)} ${y.toFixed(2)})${r?` rotate(${r.toFixed(2)})`:''}${s!==1?` scale(${Array.isArray(s)?s.map(v=>v.toFixed(4)).join(' '):s.toFixed(4)})`:''}`,o);
const R=(x,y,w,h,f,r=0,x2='')=>`<rect x="${x}" y="${y}" width="${Math.max(0,w)}" height="${Math.max(0,h)}" fill="${f}"${r?` rx="${r}"`:''} ${x2}/>`;
const C=(x,y,r,f,x2='')=>`<circle cx="${x}" cy="${y}" r="${Math.max(0,r)}" fill="${f}" ${x2}/>`;
const L=(x,y,rx,ry,f,x2='')=>`<ellipse cx="${x}" cy="${y}" rx="${Math.max(0,rx)}" ry="${Math.max(0,ry)}" fill="${f}" ${x2}/>`;
const D=(d,f='none',st='',w=0,x2='')=>`<path d="${d}" fill="${f}"${st?` stroke="${st}" stroke-width="${w}" stroke-linecap="round" stroke-linejoin="round"`:''} ${x2}/>`;
const Y=(p,f,x2='')=>`<polygon points="${p.map(q=>q.map(v=>v.toFixed(1)).join()).join(' ')}" fill="${f}" ${x2}/>`;
const clip=(x,y,w,h,r,c)=>{const i='k'+(uid++);return`<clipPath id="${i}"><rect x="${x}" y="${y}" width="${Math.max(0,w)}" height="${Math.max(0,h)}" rx="${r}"/></clipPath><g clip-path="url(#${i})">${c}</g>`};
const cclip=(x,y,r,c)=>{const i='k'+(uid++);return`<clipPath id="${i}"><circle cx="${x}" cy="${y}" r="${Math.max(0,r)}"/></clipPath><g clip-path="url(#${i})">${c}</g>`};
const glow=(x,y,r,col,o=.5)=>{const i='k'+(uid++);return`<radialGradient id="${i}"><stop offset="0" stop-color="${col}" stop-opacity="${o}"/><stop offset="1" stop-color="${col}" stop-opacity="0"/></radialGradient><circle cx="${x}" cy="${y}" r="${r}" fill="url(#${i})"/>`};
const vgrad=(x,y,w,h,a,b,oa=1,ob=1)=>{const i='k'+(uid++);return`<linearGradient id="${i}" x2="0" y2="1"><stop offset="0" stop-color="${a}" stop-opacity="${oa}"/><stop offset="1" stop-color="${b}" stop-opacity="${ob}"/></linearGradient>${R(x,y,w,h,`url(#${i})`)}`};
const T=(x,y,s,z,f=WH,o={})=>`<text x="${x}" y="${y}" font-family="${o.b?'B':'H'}" font-weight="${o.w??(o.b?650:800)}" font-size="${z}" fill="${f}" text-anchor="${o.a??'middle'}" letter-spacing="${o.ls??(o.b?0:-z*.022)}"${o.st?` stroke="${o.st}" stroke-width="${o.sw??z*.16}" stroke-linejoin="round" paint-order="stroke"`:''}>${s}</text>`;
const tw=(s,z,b)=>String(s).length*z*(b?.53:.55);
// a label: solid pill, dark type
const pill=(x,y,s,z,bg=WH,f=INK,k=1)=>{const w=tw(s,z,1)+z*1.3,h=z*1.75;return k<=0?'':at(x,y,k,R(-w/2,-h/2+5,w,h,'#00000040',h/2)+R(-w/2,-h/2,w,h,bg,h/2)+T(0,z*.35,s,z,f,{b:1,w:700}))};
const em=(n,x,y,s,r=0,o)=>{if(!EM[n])throw Error('no emoji '+n);return at(x,y,s/32,g(EM[n],'translate(-16 -16)'),r,o)};
// a camera on a 1920x1080 set: it never looks past the edge
const view=(cx,cy,z,c)=>{const m=960/Math.max(1,z),n=540/Math.max(1,z);return free(cl(cx,m,W-m),cl(cy,n,H-n),z,c)};
const free=(cx,cy,z,c,r=0)=>g(c,`translate(960 540)${r?` rotate(${r})`:''} scale(${z.toFixed(4)}) translate(${(-cx).toFixed(2)} ${(-cy).toFixed(2)})`);
const len=p=>{let s=0;for(let i=1;i<p.length;i++)s+=Math.hypot(p[i][0]-p[i-1][0],p[i][1]-p[i-1][1]);return s};
const alongP=(p,k)=>{let d=len(p)*cl(k);for(let i=1;i<p.length;i++){const q=Math.hypot(p[i][0]-p[i-1][0],p[i][1]-p[i-1][1]);if(d<=q||i==p.length-1){const m=q?cl(d/q):0;return[lp(p[i-1][0],p[i][0],m),lp(p[i-1][1],p[i][1],m)]}d-=q}return p[0]};
const curve=(a,b,c,d,n=40)=>Array.from({length:n+1},(_,i)=>{const t=i/n,u=1-t;return[0,1].map(k=>u**3*a[k]+3*u*u*t*b[k]+3*u*t*t*c[k]+t**3*d[k])});
const pathTo=(p,k)=>{const e=alongP(p,k);let d=len(p)*cl(k),o=`M${p[0][0].toFixed(1)} ${p[0][1].toFixed(1)}`;for(let i=1;i<p.length;i++){const q=Math.hypot(p[i][0]-p[i-1][0],p[i][1]-p[i-1][1]);if(d<=q)break;d-=q;o+=`L${p[i][0].toFixed(1)} ${p[i][1].toFixed(1)}`}return o+`L${e[0].toFixed(1)} ${e[1].toFixed(1)}`};
const line=(p,k,col,w=12,o=1,dash='')=>k<=0?'':D(pathTo(p,k),'none',col,w,`opacity="${o}"${dash?` stroke-dasharray="${dash}"`:''}`);
// ---------- people: Avataaars busts, with a body, arms and legs added ----------
const WHO={
 bob:{skin:'#8D5A3B',hair:'#1C1410',facialHair:'#1C1410',clothes:MUST,shade:'#B47E0E',leg:'#7A2E3E',leg2:'#5F2230',shoe:'#F4F1EA',top:'shortFlat',cloth:'hoodie',fh:'beardLight'},
 alice:{skin:'#B0694A',hair:'#23130F',clothes:RED,shade:'#93211F',leg:'#2E7D56',leg2:'#225F41',shoe:'#F4F1EA',top:'straight02',cloth:'blazerAndShirt'},
 cheat:{skin:'#EBC1A0',hair:'#2B2B33',hat:'#5B3FA8',accessories:'#15151A',clothes:'#45455E',shade:'#30304A',leg:'#3A3A48',leg2:'#2B2B36',shoe:'#8B5CF6',top:'winterHat02',cloth:'hoodie',acc:'sunglasses'}};
const EX={happy:['default','default','smile'],joy:['happy','raisedExcited','smile'],laugh:['happy','raisedExcited','smile'],shock:['surprised','raisedExcited','screamOpen'],wow:['surprised','raisedExcited','disbelief'],mad:['squint','angry','grimace'],sad:['default','sadConcerned','sad'],off:['side','upDown','serious'],worry:['default','sadConcerned','concerned'],roll:['eyeRoll','flatNatural','disbelief'],calm:['default','default','default'],smirk:['default','upDown','twinkle'],flat:['default','flatNatural','serious'],sly:['side','angry','twinkle'],tired:['closed','flatNatural','sad'],wink:['wink','raisedExcited','smile']};
const fillAv=(s,p)=>s.replace(/\{(\w+)\}/g,(m,k)=>p[k]??'#888');
const BASE=AV.base.split('{{')[0].replace(/<g transform="translate\(0 170\)">$/,''); // the bare head and shoulders
function bust(who,ex,t,o={}){ // 264x280, bottom centre at (132,280)
  const p={...WHO[who],...o.p},e=EX[ex]||EX.calm,ph=who.length*1.3+(o.ph||0),bl=((t+ph)%3.1)<.13&&!/happy|closed/.test(e[0])?.12:1;
  const [lx,ly]=o.look||[0,0],nod=(o.nod??0)+wig(t,.22,ph)*1.1,S=(k,n)=>fillAv(AV[k][n],p);
  const face=at(78+lx*.7,134+ly*.7,1,S('mouth',e[2]))+at(104+lx,122+ly,1,fillAv(AV.nose,p))+at(76+lx,90+ly+22*(1-bl),[1,bl],S('eyes',e[0]))+at(76+lx*.9,82+ly+(o.brow||0),1,S('eyebrows',e[1]));
  const turn=c=>g(c,`rotate(${nod.toFixed(2)} 132 205)`);
  return turn(fillAv(BASE,p))+at(0,170,1,S('clothing',p.cloth).replace(/#E6E6E6/gi,'#1E1A22'))+turn(face+(p.fh?at(49+lx*.7,72+ly*.7,1,S('facialHair',p.fh)):'')+at(-1,0,1,S('top',p.top))+(p.acc?at(62+lx,42+ly,1,S('accessories',p.acc)):''))}
const ik=(a,b,l1,l2,s)=>{let dx=b[0]-a[0],dy=b[1]-a[1],d=Math.min(l1+l2-.5,Math.max(Math.abs(l1-l2)+.5,Math.hypot(dx,dy))),q=Math.atan2(dy,dx),c=Math.acos(cl((l1*l1+d*d-l2*l2)/(2*l1*d),-1,1));return[a[0]+cos(q+c*s)*l1,a[1]+sin(q+c*s)*l1]};
const HANDS={rest:[[84,436],[180,436]],pad:[[84,372],[180,372]],shrug:[[-6,320],[270,320]],cheer:[[-4,96],[268,96]],waveR:[[84,436],[276,120]],up:[[84,436],[232,92]],think:[[84,400],[160,212]],phone:[[84,436],[186,330]],hips:[[40,390],[224,390]],desk:[[62,420],[202,420]],down:[[30,452],[234,452]],pointR:[[84,436],[330,276]],pointL:[[-66,276],[180,436]]};
const mixH=(a,b,k)=>{a=HANDS[a]||a;b=HANDS[b]||b;return a.map((p,i)=>p.map((v,j)=>lp(v,b[i][j],k)))};
const hand=(x,y,sk,r=23)=>C(x,y,r,sk)+D(`M${x-9} ${y+9}Q${x} ${y+15} ${x+9} ${y+9}`,'none','#00000022',4);
const PAD=at(0,0,1,g(EM['video-game'],'translate(-16 -16)'));
function person(who,ex,x,y,s,t,o={}){ // (x,y) is the hip; about 400 tall above it
  const p={...WHO[who],...o.p},br=wig(t,.27,who.length)*2,HN=o.hands||'rest';let [hl,hr]=Array.isArray(HN)?HN:HANDS[HN];
  if(HN=='pad'){const j=o.calm?0:1;hl=[hl[0],hl[1]+wig(t,2.3)*2.4*j];hr=[hr[0],hr[1]+wig(t,2.9,1)*2.4*j]}
  const padOn=HN=='pad'||o.pad;if(HN=='waveR')hr=[hr[0]+wig(t,1.7)*26,hr[1]+Math.abs(wig(t,1.7))*8];
  if(HN=='cheer'){hl=[hl[0]+wig(t,2)*8,hl[1]+wig(t,2.6)*14];hr=[hr[0]-wig(t,2)*8,hr[1]+wig(t,2.6,.8)*14]}
  const hop=o.hop?Math.abs(sin(t*7+who.length))*o.hop:0;
  const legs=o.legs=='sit'?[[-1,98],[1,166]].map(([d,hx])=>D(`M${hx} 436L${132+d*62} 486`,'none',p.leg2,70)+D(`M${132+d*62} 488L${132+d*(66)} 620`,'none',p.leg,58)+at(132+d*70,640,1,D('M-34 14Q-36 -18 -6 -20H10Q36 -16 38 14Z',p.shoe)+R(-35,10,74,9,'#0000002e',4))).join('')
   :o.legs=='stand'?[[-1,102],[1,162]].map(([d,hx])=>D(`M${hx} 430L${hx+d*(4+(o.step||0)*d)} 640`,'none',d<0?p.leg2:p.leg,62)+at(hx+d*8,664,1,D('M-34 14Q-36 -18 -6 -20H10Q36 -16 38 14Z',p.shoe)+R(-35,10,74,9,'#0000002e',4))).join(''):'';
  const torso=D('M58 262H206V424Q206 452 178 452H86Q58 452 58 424Z',p.clothes)+(who=='alice'?D('M100 262H164L156 452H108Z','#1E1A22')+D('M100 262L108 452H92L84 262Z M164 262L156 452H172L180 262Z',p.shade):R(58,430,148,22,p.shade,10)+D('M88 372H176L186 418H78Z',p.shade));
  const arm=(sx,h,b)=>{const a=[sx,264],j=ik(a,h,98,96,b),d=`M${a[0]} ${a[1]}L${j[0].toFixed(1)} ${j[1].toFixed(1)}L${h[0].toFixed(1)} ${h[1].toFixed(1)}`;
    const q=Math.atan2(h[1]-j[1],h[0]-j[0]),c=[h[0]-cos(q)*20,h[1]-sin(q)*20];
    return D(d,'none',p.shade,55)+D(d,'none',p.clothes,47)+D(`M${(c[0]-sin(q)*20).toFixed(1)} ${(c[1]+cos(q)*20).toFixed(1)}L${(c[0]+sin(q)*20).toFixed(1)} ${(c[1]-cos(q)*20).toFixed(1)}`,'none',p.shade,13)+hand(h[0]+cos(q)*8,h[1]+sin(q)*8,p.skin)};
  const bent=(sx,h)=>h[1]>250?(sx<132?1:-1):(sx<132?-1:1);
  const prop=padOn?at((hl[0]+hr[0])/2,(hl[1]+hr[1])/2-4,4.5,PAD,wig(t,.9)*3):HN=='phone'?at(hr[0]-4,hr[1]-26,3.4,g(EM['mobile-phone'],'translate(-16 -16)'),8):'';
  const inner=legs+g(torso+g(bust(who,ex,t,o),`translate(0 ${br.toFixed(2)})`),`rotate(${(o.lean||0).toFixed(2)} 132 440)`)+(padOn?arm(54,hl,bent(54,hl))+arm(210,hr,bent(210,hr))+prop+at(hl[0]+8,hl[1]+6,1,C(0,0,17,p.skin))+at(hr[0]-8,hr[1]+6,1,C(0,0,17,p.skin)):prop+arm(54,hl,bent(54,hl))+arm(210,hr,bent(210,hr)));
  return at(x,y-hop*s,[s*(o.flip?-1:1),s*(o.sq||1)],g(inner,'translate(-132 -440)'),0,o.o)}
// a head and shoulders seen from behind, on the couch
function back(who,x,y,s,t){const p=WHO[who],n=wig(t,.2,who.length)*1.6;
  return at(x,y,s,D('M-104 200V120Q-100 62 -40 52H40Q100 62 104 120V200Z',p.clothes)+(who=='bob'?D('M-56 58Q0 104 56 58L64 82Q0 132 -64 82Z',p.shade):'')+g((who=='bob'?C(-58,-22,13,p.skin)+C(58,-22,13,p.skin)+R(-26,20,52,48,p.skin,10)+D('M-56 -10Q-62 -92 -8 -98Q62 -100 57 -10Q54 34 30 40H-30Q-54 34 -56 -10Z',p.hair)+D('M10 -98L30 -112L28 -98L46 -106L42 -90Z',p.hair):D('M-66 -20Q-66 -104 0 -104Q66 -104 66 -20L74 112Q0 132 -74 112Z',p.hair)+D('M-30 -80Q-38 20 -34 112M22 -86Q34 10 30 116','none','#ffffff12',5)),`rotate(${n})`))}
// ---------- Humaaans: the rest of the world ----------
const HB={'#B28B67':0,'#997659':1};
function hum(h,tor,leg,c,x,y,s,o={}){const m=(part)=>part.replace(/#[0-9A-Fa-f]{6}/g,q=>c[q.toUpperCase()]||q),sit=o.sit;let l=HUM[sit?'sitting':'standing'][leg];if(sit)l=l.replace(/<polygon[^>]*><\/polygon>/g,'');
  const hd=m(HUM.head[h]).replace(/#191847/g,c.hair||'#191847');
  return at(x,y,[s*(o.flip?-1:1),s],g(g(m(l),'translate(0 187)')+g(at(82,0,1,hd,o.nod||0)+at(22,82,1,m(HUM.torso[tor])),`rotate(${o.sway||0} 130 190)`),`translate(-140 ${sit?-353:-426})`),0,o.o)}
const SK=[['#EBC1A0','#D3A583'],['#8D5A3B','#744730'],['#C98F6B','#AF7754'],['#5F3A26','#4B2D1D'],['#F1CDB2','#D9B094']];
const sk=(i,o={})=>({'#B28B67':SK[i][0],'#997659':SK[i][1],...o});
const HBOB=()=>['ShortBeard','Hoodie','SkinnyJeansWalk',{...sk(1),'#FF9B21':MUST,'#E87613':'#B47E0E','#2B44FF':'#7A2E3E','#1F28CF':'#5F2230','#2F3676':'#7A2E3E',hair:'#1C1410','#191847':'#3A1720'}];
const HALI=()=>['Long','Jacket2','SweatPants',{...sk(2),'#FF4133':RED,'#DB2721':'#93211F','#89C5CC':'#2E7D56','#69A1AC':'#225F41',hair:'#23130F','#191847':'#23130F','#C5CFD6':'#1E1A22','#DDE3E9':'#1E1A22'}];
const CAST=[['Afro','Jacket2','Jogging',sk(3,{'#FF4133':'#7C3AED','#DB2721':'#5B21B6'})],['Hijab','PointingForward','SweatPants',sk(2,{'#1F28CF':'#0EA5A4','#2026A2':'#0B7F7E'})],['Turban','LongSleeve','SkinnyJeans',sk(2,{'#C5CFD6':'#F59E0B','#AFB9C5':'#C97F06'})],['Airy','Hoodie','Shorts',sk(0)],['Short2','LabCoat','BaggyPants',sk(4)],['Curly','PointingUp','SkinnyJeans',sk(1,{'#1F28CF':'#EF4444','#2026A2':'#B91C1C'})],['Chongo','TurtleNeck','Skirt',sk(4,{'#FF4133':'#22A06B','#DB2721':'#197A51'})],['NoHair','TrenchCoat','SweatPants',sk(3)]];
// ---------- the blocky players, in the colours of the real recording ----------
const MC={bob:{sk:'#7B4B33',sk2:'#5E3725',ha:'#1C1410',to:'#D9981C',to2:'#A9730F',le:'#8A3346',le2:'#6B2535',sh:'#3B2A26',beard:1},
 alice:{sk:'#B0694A',sk2:'#94553A',ha:'#23130F',to:'#B32C2A',to2:'#8A1F1E',le:'#2E8A5C',le2:'#226B46',sh:'#7A3B2A',mid:'#1E1A22',long:1},
 cheat:{sk:'#EBC1A0',sk2:'#CFA27E',ha:'#5B3FA8',to:'#45455E',to2:'#30304A',le:'#3A3A48',le2:'#2B2B36',sh:'#8B5CF6',shades:1}};
function mc(who,x,y,u,o={}){const m=MC[who],r=(a,b,w,h,f)=>`<rect x="${a}" y="${b}" width="${w}" height="${h}" fill="${f}"/>`,sw=sin(o.walk||0)*(o.walk!=null?38:0),rot=(c,a,px,py)=>`<g transform="rotate(${a.toFixed(1)} ${px} ${py})">${c}</g>`;let s='';
  const leg=(a,f)=>r(a,-12,4,12.2,f)+r(a,-2,4,2.2,m.sh)+r(a+1,-9,1,2,'#00000018'),arm=(a,f)=>r(a,-24,4,12,f)+r(a,-15,4,3,m.sk)+r(a+1,-21,1,3,'#00000014');
  if(o.dir===0||o.front){s=rot(leg(-4,m.le2),sw*.4,-2,-12)+rot(leg(0,m.le),-sw*.4,2,-12)+r(-4,-24,8,12.2,m.to)+(m.mid?r(-1.5,-24,3,12.2,m.mid):r(-3,-15,6,1,m.to2))+r(-4,-13,8,1,m.to2)+rot(arm(-8,m.to2),sw*.5+(o.armL||0),-6,-23)+rot(arm(4,m.to2),-sw*.5+(o.armR||0),6,-23)
    +g(r(-4,-32,8,8.1,m.sk)+r(-4,-32,8,2,m.ha)+r(-4,-30,1,m.long?6:2,m.ha)+r(3,-30,1,m.long?6:2,m.ha)+(m.shades?r(-3.5,-28.6,7,1.8,'#101014'):r(-3,-28,1,1,'#fff')+r(-2,-28,1,1,INK)+r(1,-28,1,1,INK)+r(2,-28,1,1,'#fff'))+(m.beard?r(-3,-26,6,2.1,m.ha)+r(-1,-25.6,2,.6,m.sk2):r(-1,-25.6,2,.6,m.sk2)),o.headRot?`rotate(${o.headRot} 0 -24)`:'')}
  else{s=rot(arm(-2,m.to2),sw+(o.armB||0),0,-23)+rot(leg(-2,m.le2),-sw,0,-12)+rot(leg(-2,m.le),sw,0,-12)+r(-2.4,-24,4.8,12.2,m.to)+(m.mid?r(1.2,-24,1.2,12.2,m.mid):'')+r(-2.4,-13,4.8,1,m.to2)+(o.item||'')
    +g(r(-4,-32,8,8.1,m.sk)+r(-4,-32,8,2,m.ha)+r(-4,-30,m.long?4:3,m.long?6.1:3,m.ha)+(m.shades?r(0,-28.6,4.2,1.8,'#101014')+r(-3,-28.4,3,.8,'#101014'):r(2,-28,1,1,INK)+r(1,-28,1,1,'#fff'))+(m.beard?r(-1,-26,5,2.1,m.ha):r(2,-25.6,2,.6,m.sk2)),o.headRot?`rotate(${o.headRot} 0 -24)`:'')
    +rot(arm(-2,m.to)+(o.hold||''),-sw+(o.armF||0),0,-23)}
  return at(x,y-(o.jump||0),[u*((o.dir||1)<0?-1:1),u],s,o.rot||0,o.o)}
// the server's box, exactly as in the recording
const box=(x,y,u,k=1,col=SRV,w=5)=>k<=0?'':`<g fill="none" stroke="${col}" stroke-width="${w}" opacity="${k}"><rect x="${x-5.4*u}" y="${y-33*u}" width="${10.8*u}" height="${33.4*u}"/><path d="M${x-5.4*u} ${y-33*u}l${2.2*u} ${1.6*u}h${10.8*u}M${x+5.4*u} ${y-33*u}l${2.2*u} ${1.6*u}V${y-1.4*u}l${-2.2*u} ${1.8*u}M${x-5.4*u} ${y+.4*u}l${2.2*u} ${-1.8*u}h${10.8*u}M${x-3.2*u} ${y-31.4*u}V${y-1.4*u}" opacity=".45"/></g>`;
// a blocky landscape w wide and h high, ground at gy
function world(w,h,sx,gy,o={}){const B=o.b||64;let s=R(0,0,w,h,o.sky||'#8CC8FF')+R(0,gy-B*3.4,w,B*3.4,'#B6DEFF','','opacity=".6"');
  for(let i=Math.floor(sx*.15/420)-1;i<(sx*.15+w)/420+1;i++){const x=i*420-sx*.15+rnd(i)*160,y=B*(.6+rnd(i+9)*1.5);s+=R(x,y,B*3.2,B*.55,'#fff',0,'opacity=".85"')+R(x+B*.7,y-B*.5,B*1.8,B*.55,'#fff',0,'opacity=".85"')}
  for(let i=Math.floor(sx*.4/B)-1;i<(sx*.4+w)/B+1;i++){const n=Math.round(1.6+1.5*sin(i*.35)+1.1*sin(i*.83+2)+.5);if(n>0)s+=R(i*B-sx*.4,gy-n*B*.7,B+1,n*B*.7+4,'#79C07E')}
  for(let i=Math.floor(sx/ (B*5))-1;i<(sx+w)/(B*5)+1;i++){if(rnd(i+3)<.35||o.bare)continue;const x=i*B*5-sx+rnd(i)*B*2,q=B*.62,hh=2+Math.round(rnd(i+5));s+=R(x-q*.3,gy-q*hh,q*.6,q*hh+2,'#8A5A34')+R(x-q*1.5,gy-q*(hh+1.7),q*3,q*1.8,'#3F9A4B')+R(x-q*.9,gy-q*(hh+2.6),q*1.8,q,'#4BAE58')+R(x-q*1.5,gy-q*(hh+.6),q,q*.4,'#358540')}
  for(let i=Math.floor(sx/B)-1;i<(sx+w)/B+1;i++){const x=i*B-sx;s+=R(x,gy,B+1,h-gy,i%2?'#8F6239':'#946740')+R(x,gy,B+1,B*.34,i%2?'#5DBB4F':'#66C557')+R(x+B*rnd(i)*.7,gy+B*.34,B*.2,B*.14,'#5DBB4F')+R(x+B*.7*rnd(i+4),gy+B*(.6+rnd(i+2)*.9),B*.16,B*.12,'#7A5230')+R(x+B*.7*rnd(i+6),gy+B*(1.2+rnd(i+1)*.9),B*.16,B*.12,'#A87A4C')}
  return s}
// a monitor holding a picture; content is drawn in 0..w,0..h
const screen=(x,y,w,h,c,o={})=>(o.stand===0?'':D(`M${x+w/2-46} ${y+h}h92l16 70h-124Z`,'#2A2F3B')+R(x+w/2-130,y+h+62,260,16,'#3A4150',8))+R(x-16,y-16,w+32,h+32,o.bez||'#1B1F29',22)+clip(x,y,w,h,8,g(c,`translate(${x} ${y})`));
// ---------- the server ----------
const leds=(x,y,n,t,s=0)=>Array.from({length:n},(_,i)=>C(x+i*15,y,4.6,rnd(Math.floor(t*(3+rnd(s+i)*5))+i*7+s*13)>.4?(i%3==1?AMB:PRE):'#33404F')).join('');
const rack=(x,y,s,t,o={})=>at(x,y,s,L(0,2,120,12,'#00000040')+R(-100,-330,200,330,'#2B3444',14)+R(-88,-318,176,306,'#1B2230',8)+[0,1,2,3,4].map(i=>R(-78,-308+i*59,156,50,'#2F3A4C',6)+leds(-60,-283+i*59,3,t,i+(o.seed||0))+[0,1,2,3].map(k=>R(4+k*17,-297+i*59,8,28,'#1B2230',3)).join('')).join('')+(o.glow?R(-100,-330,200,330,'none',14,`stroke="${SRV}" stroke-width="6" opacity="${o.glow}"`):''),0,o.o);
const whistle=(x,y,s,r=0)=>at(x,y,s,C(0,0,20,AMB)+C(0,0,8,'#B77F0A')+D('M-6 -20H42V-4H14Z',AMB)+R(28,-22,8,18,'#B77F0A',2),r);
// the referee: a server in a striped shirt. (x,y) is the ground
function ref(x,y,s,t,o={}){const k=o.k??1,m=o.mood||'calm',b=wig(t,.5)*2;let [hl,hr]=o.hands||[[-150,-150],[150,-150]];
  const eye=(ex)=>m=='happy'?D(`M${ex-15} -352Q${ex} -374 ${ex+15} -352`,'none',SRV,9):m=='stern'?R(ex-14,-366,28,18,SRV,4)+D(`M${ex-20} ${ex<0?-388:-372}L${ex+20} ${ex<0?-372:-388}`,'none',SRV,8):R(ex-11,-374,22,((t+1)%3.3)<.12?5:30,SRV,8);
  const arm=(sx,h,q0)=>{const q=h[1]<-262?-q0:q0;const j=ik([sx,-262],h,86,84,q),d=`M${sx} -262L${j[0].toFixed(1)} ${j[1].toFixed(1)}L${h[0].toFixed(1)} ${h[1].toFixed(1)}`;return D(d,'none','#141821',38)+D(d,'none','#F4F4F0',30)+D(d,'none','#141821',30,'stroke-dasharray="1 42" stroke-linecap="butt"').replace('stroke-dasharray="1 42"','stroke-dasharray="16 18"').replace('stroke-linecap="round"','stroke-linecap="butt"')+C(h[0],h[1],23,WH)+C(h[0],h[1],23,'none','stroke="#141821" stroke-width="4"')};
  const legs=[-46,46].map(q=>D(`M${q} -74V-22`,'none','#141821',30)+D(`M${q-30} 0Q${q-32} -30 ${q-4} -32H${q+8}Q${q+34} -26 ${q+36} 0Z`,'#141821')+R(q-31,-8,68,9,WH,4)).join('');
  const st=clip(-104,-290,208,150,0,R(-104,-290,208,150,WH)+[-104,-60,-16,28,72].map(q=>R(q,-290,24,150,'#141821')).join('')+D('M-34 -290L0 -246L34 -290Z','#2B3444'));
  return at(x,y,s,L(0,4,150,15,'#00000040')+(k>0?at(0,0,[1,k],legs):'')+g(R(-112,-418,224,350,'#2B3444',22)+R(-96,-404,192,104,'#0C1220',14)+eye(-42)+eye(42)+(m=='stern'?R(-16,-322,32,7,SRV,3):D('M-18 -326Q0 -310 18 -326','none',SRV,7))+(k>0?g(st,'',k):'')+R(-96,-132,192,52,'#1B2230',8)+leds(-78,-106,4,t,3)+[0,1,2,3].map(q=>R(14+q*18,-122,9,32,'#33404F',3)).join('')
    +(k>.5?D('M-30 -288Q-8 -214 6 -206','none',AMB,5)+whistle(4,-196,.8,o.blow?-20:10):'')+(k>0?at(0,0,1,arm(-108,hl,1)+arm(108,hr,-1),0,k):'')+(o.card?at(hr[0]+4,hr[1]-52,1,R(-24,-36,48,72,o.card,6),8):''),`translate(0 ${b.toFixed(2)})`),0,o.o)}
const puff=(x,y,s,f=WH,x2='')=>at(x,y,s,D('M-120 50Q-180 50 -180 0Q-180 -48 -128 -52Q-118 -112 -52 -112Q-10 -150 44 -118Q104 -118 116 -62Q178 -56 178 -4Q178 50 122 50Z',f,'',0,x2));
const cloudSrv=(x,y,s,t,o={})=>at(x,y+wig(t,.25)*4,s,puff(0,10,1.5,'#DCE6F2')+puff(0,0,1.42,WH)+rack(0,64,.62,t,o));
// ---------- your move is a key: solid = the move, dashed green = the preview, cyan with a tick = the server's answer ----------
const key=(x,y,s,kind='move',o={})=>{const [f,d,c]=kind=='pre'?['#D7FBEA','#8FE3C0','#0B6B4B']:kind=='srv'?['#CFF7FE','#6FDDF0','#0B5D6E']:kind=='bad'?['#FFD9D9','#F29A9A','#8E1B1B']:[WH,'#C6CBD6',INK];
  return at(x,y,s,(o.trail?[1,2,3].map(i=>R(-o.trail*(26+i*26)-6,-14+i*3,22,8,kind=='srv'?SRV:kind=='pre'?PRE:WH,4,`opacity="${.75-i*.2}"`)).join(''):'')+R(-46,-36+(o.down||0),92,88-(o.down||0),d,18)+R(-46,-46+(o.down||0),92,84,f,18,kind=='pre'?`stroke="${PRE}" stroke-width="6" stroke-dasharray="14 9"`:kind=='srv'?`stroke="${SRV}" stroke-width="6"`:'')+T(0,14+(o.down||0),o.l||'W',50,c)+(kind=='srv'?at(42,-40,.9,C(0,0,22,'#0E9FB5')+D('M-10 0L-3 8L11 -8','none','#fff',6)):kind=='bad'?at(42,-40,.9,C(0,0,22,BAD)+D('M-8 -8L8 8M8 -8L-8 8','none','#fff',6)):''),o.r||0,o.o)};
const tick=(x,y,s,k=1)=>k<=0?'':at(x,y,s*k,C(0,0,40,'#0FA968')+D('M-18 1L-5 15L20 -14','none','#fff',11));
const cross=(x,y,s,k=1)=>k<=0?'':at(x,y,s*k,C(0,0,46,WH)+C(0,0,40,BAD)+D('M-14 -14L14 14M14 -14L-14 14','none','#fff',11));
const watch=(x,y,s,a,o={})=>at(x,y,s,R(-12,-92,24,22,'#5A6272',5)+R(-22,-104,44,16,'#7C8596',6)+at(0,0,1,R(-9,-88,18,18,'#5A6272',4),42)+C(0,0,74,'#E9ECF1')+C(0,0,62,'#FFFFFF')+(o.arc?D(`M0 0L0 -56A56 56 0 ${a%360>180?1:0} 1 ${(sin(a*PI/180)*56).toFixed(1)} ${(-cos(a*PI/180)*56).toFixed(1)}Z`,o.arc,'',0,'opacity=".85"'):'')+Array.from({length:12},(_,i)=>at(0,0,1,R(-2.5,-56,5,i%3?8:13,'#3A4150',2),i*30)).join('')+at(0,0,1,R(-4,-48,8,56,BAD,4),a)+C(0,0,8,INK),o.r||0,o.o);
const spin=(x,y,r,t,c=WH)=>Array.from({length:8},(_,i)=>{const a=i*PI/4;return C(x+cos(a)*r,y+sin(a)*r,r*.17,c,`opacity="${(.2+.8*((i/8+1-(t*1.1)%1)%1)).toFixed(2)}"`)}).join('');
// ---------- captions: whole phrases, one line, from the script itself ----------
const nw=s=>s.toLowerCase().replace(/[^a-z0-9]/g,'');
const say=(sec,word,n=0)=>{const q=WORDS.filter(w=>w[3]==sec&&nw(w[2])==nw(word));if(!q[n])throw Error(`no word ${word} in ${sec}`);return q[n][0]};
const sec=s=>SECS.find(q=>q[0]==s);
const CUES=(()=>{const MAX=44,out=[];let cur=[];const txt=a=>a.map(w=>w[2]).join(' '),flush=()=>{if(cur.length)out.push(cur);cur=[]};const clauses=[];
  for(const w of WORDS){cur.push(w);const nx=WORDS[WORDS.indexOf(w)+1];if(/[.?!,:—]$/.test(w[2])||!nx||nx[3]!=w[3])flush()}
  const cs=out.splice(0);const weak=/^(a|an|the|to|of|in|on|and|or|your|you|is|be|it|that|for|from|at|by|as|into|own|same)$/i;
  const parts=[];for(const c of cs){if(txt(c).length<=MAX){parts.push(c);continue}const n=Math.ceil(txt(c).length/MAX);let rest=c;for(let k=n;k>1;k--){const goal=txt(rest).length/k;let b=1,bs=1e9;for(let i=1;i<rest.length;i++){const L=txt(rest.slice(0,i)).length;if(L>MAX)break;const sc=Math.abs(L-goal)+(weak.test(nw(rest[i-1][2]))?12:0);if(sc<bs){bs=sc;b=i}}parts.push(rest.slice(0,b));rest=rest.slice(b)}parts.push(rest)}
  const mer=[];for(const c of parts){const p=mer[mer.length-1];if(p&&p[0][3]==c[0][3]&&!/[.?!]$/.test(p[p.length-1][2])&&txt(p).length+txt(c).length+1<=MAX&&c[0][0]-p[p.length-1][1]<.5)p.push(...c);else mer.push([...c])}
  const q=mer.map(c=>({a:c[0][0],b:c[c.length-1][1],s:txt(c)}));q.forEach((c,i)=>{const n=q[i+1];c.b=n?Math.min(n.a,Math.max(c.b+.45,c.a+1)):c.b+.9;if(n&&n.a-c.b<.25)c.b=n.a});return q})();
const caption=t=>{const c=CUES.find(c=>t>=c.a-.04&&t<c.b-.04);if(!c)return'';const z=46,m=`<text id="cap" x="960" y="1009" font-family="B" font-weight="650" font-size="${z}" fill="#fff" text-anchor="middle">${c.s}</text>`;const w=CAPW[c.s]||tw(c.s,z,1);return R(960-w/2-30,955,w+60,76,'#0B0E14',18,'opacity=".86"')+m};
const CAPW={};

const badge=(who,x,y,r,ex,t,o={})=>at(x,y,o.k??1,C(0,0,r+7,o.ring||WH)+C(0,0,r,o.bg||'#5B7BC7')+cclip(0,0,r,at(-132*r/112,-168*r/112+r*.12,r/112,bust(who,ex,t,o))));
const mask=(x,y,s,f=PRE,r=0,o)=>at(x,y,s,D('M-150 -44Q-75 -74 0 -40Q75 -74 150 -44Q160 44 84 58Q30 62 0 22Q-30 62 -84 58Q-160 44 -150 -44Z',f)+D('M-150 -44Q-75 -74 0 -40Q75 -74 150 -44L148 -26Q75 -56 0 -22Q-75 -56 -148 -26Z','#ffffff',"",0,'opacity=".25"')+D('M-112 2Q-76 -30 -34 8Q-76 34 -112 2ZM112 2Q76 -30 34 8Q76 34 112 2Z',INK),r,o);
const img=(src,x,y,w,h,x2='')=>`<image href="${src}" x="${x}" y="${y}" width="${w}" height="${h}" preserveAspectRatio="none" ${x2}/>`;
const wifi=(x,y,s,t,c=PRE)=>at(x,y,s,C(0,0,11,c)+[1,2,3].map(i=>D(`M${-i*24} ${-i*20}A${i*33} ${i*33} 0 0 1 ${i*24} ${-i*20}`,'none',c,11,`opacity="${(.35+.65*(((t*2)%4)>i-1?1:0)).toFixed(2)}"`)).join(''));
const stamp=(x,y,s,txt,k,c=BAD,r=-8)=>k<=0?'':at(x,y,s*lp(2.1,1,eo(cl(k))),R(-tw(txt,60)/2-34,-56,tw(txt,60)+68,112,WH,16,`stroke="${c}" stroke-width="10"`)+T(0,21,txt,60,c),r,cl(k*2.2));
