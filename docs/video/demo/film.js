// The LMP demo film. render(t) draws the whole picture for second t: no state, so frames can be made in any order.
const G='#34D399',BL='#60A5FA',AM='#FBBF24',RD='#F87171',VI='#F9A8D4',CY='#22D3EE',W='#F4F4F5',MU='#F4F4F5',FA='#52525B',CARD='#18181B',LINE='#FFFFFF55';
ASSETS['block-alice'].b=ASSETS['block-alice'].b.replaceAll('#A78BFA','#F472B6');for(const n of ['laptop','tv','desktop-pc'])ASSETS[n].b=ASSETS[n].b.replaceAll('#A78BFA','#F472B6');
const DUR=241, S=Math.sin, PI=Math.PI;
const cl=(x,a=0,b=1)=>Math.min(b,Math.max(a,x)), lerp=(a,b,k)=>a+(b-a)*k;
const pr=(t,a,d=.5)=>cl((t-a)/d), eo=x=>1-Math.pow(1-x,3), io=x=>x<.5?4*x*x*x:1-Math.pow(-2*x+2,3)/2;
const E=(t,a,d=.5)=>eo(pr(t,a,d)), IO=(t,a,d=1)=>io(pr(t,a,d));
const back=x=>x<=0?0:x>=1?1:1+2.2*Math.pow(x-1,3)+1.2*Math.pow(x-1,2);
const pop=(t,a,d=.45)=>back(pr(t,a,d));
const win=(t,a,b,f=.3)=>Math.min(pr(t,a,f),1-pr(t,b-f,f));       // visible from a to b, with soft ends
const g=(b,tr='',o=1,x='')=>o<=0?'':`<g${tr?` transform="${tr}"`:''}${o<1?` opacity="${o.toFixed(3)}"`:''} ${x}>${b}</g>`;
const at=(x,y,s=1,b='',o=1)=>s<=0?'':g(b,`translate(${x.toFixed(2)},${y.toFixed(2)}) scale(${s.toFixed(4)})`,o);
const R=(x,y,w,h,f,r=0,e='')=>`<rect x="${x}" y="${y}" width="${Math.max(0,w)}" height="${Math.max(0,h)}" rx="${r}" fill="${f}" ${e}/>`;
const C=(x,y,r,f,e='')=>`<circle cx="${x}" cy="${y}" r="${Math.max(0,r)}" fill="${f}" ${e}/>`;
const P=(d,s,w,e='')=>`<path d="${d}" fill="none" stroke="${s}" stroke-width="${w}" stroke-linecap="round" stroke-linejoin="round" ${e}/>`;
const T=(x,y,s,z,f=W,o={})=>`<text x="${x}" y="${y}" font-family="${o.b?'B':'H'}, Arial" font-weight="${o.w||(o.b?500:700)}" font-size="${z}" fill="${f}" text-anchor="${o.a||'middle'}" letter-spacing="${o.ls??(o.b?0:-z*.025)}" ${f=='#000'||f==FA?'':`stroke="#00000066" stroke-width="${z*.13}" stroke-linejoin="round" paint-order="stroke"`} ${o.e||''}>${s}</text>`;
const pill=(x,y,s,f=G,c='#000',z=34)=>{const w=s.length*z*.54+z*1.3;return R(x-w/2,y-z*.9,w,z*1.8,f,z*.9)+T(x,y+z*.35,s,z,c,{b:1,w:700})};
// an asset, centred on x,y; parts: {name:{r,x,y,sx,sy,o}} moves a named part around its pivot
let uid=0;
function A(n,x,y,s=1,o={}){ if(s<=0||o.o<=0)return ''; const a=ASSETS[n]; let b=a.b;
  for(const [k,v] of Object.entries(o.p||{})) b=b.replace(new RegExp(`<g id="${k}"( data-pivot="([\\d.]+),([\\d.]+)")?( transform="([^"]*)")?`),(m,_,px=0,py=0,__,old='')=>
    `<g transform="translate(${v.x||0},${v.y||0}) translate(${px},${py}) rotate(${v.r||0}) scale(${v.sx??1},${v.sy??v.sx??1}) translate(${-px},${-py}) ${old}" opacity="${v.o??1}"`);
  b=b.replace(/ (id|data-pivot)="[^"]*"/g,'');
  return g(b,`translate(${x},${y}) rotate(${o.r||0}) scale(${(o.flip?-1:1)*s},${s*(o.sq||1)}) translate(${-a.w/2},${o.feet?-570:-a.h/2})`,o.o??1)}
// people: Humaaans by Pablo Stanley (CC0), recoloured, with a small face added
const LOOK={bob:{head:'Short2',skin:'#E9B08A',skin2:'#CF9069',hair:'#3B2417',a:'#3B82F6',b:'#1D4ED8',p:'#263350',p2:'#18213A',dir:1},
 alice:{head:'Long',skin:'#C98A5E',skin2:'#A96F47',hair:'#1F1720',a:'#F472B6',b:'#DB2777',p:'#4B3F72',p2:'#352B57',dir:-1},
 cheater:{head:'ShortBeard',skin:'#F0C4A0',skin2:'#D9A57E',hair:'#18181B',a:'#33333D',b:'#1D1D24',p:'#18181B',p2:'#0B0B0D',dir:1}};
const dye=(part,m)=>part.replace(/#[0-9A-Fa-f]{6}/g,c=>m[c.toUpperCase()]||c);
const TOP={idle:'Hoodie',playing:'PointingForward',annoyed:'PointingForward',puzzled:'LongSleeve',shrug:'LongSleeve',surprised:'Jacket2',cheering:'PointingUp',waving:'PointingUp',pointing:'PointingUp'};
function man(who,mood,x,y,s,t,o={}){ const L=LOOK[who]||LOOK.bob, ph=who[0]=='a'?1.3:0, bad=mood=='annoyed', sit=o.sit, top=who=='cheater'&&!/playing/.test(mood)?'TrenchCoat':TOP[mood]||'Hoodie';
  const m={'#B28B67':L.skin,'#997659':L.skin2,'#191847':L.hair}, cloth={'#B28B67':L.skin,'#997659':L.skin2,'#1F28CF':L.a,'#2026A2':L.b,'#FF9B21':L.a,'#E87613':L.b,'#FF4133':L.a,'#DB2721':L.b,'#C5CFD6':L.a,'#AFB9C5':L.b,'#89C5CC':L.a,'#69A1AC':L.b,'#191847':'#0B0B0D'},
    pants={'#B28B67':L.skin,'#2B44FF':L.p,'#1F28CF':L.p2,'#2F3676':L.p,'#191847':L.p2,'#E4E4E4':'#F4F4F5'};
  let legs=HUM[sit?'sitting':'standing'][sit?'SkinnyJeans':o.walk?'SkinnyJeansWalk':'SkinnyJeans']; if(sit)legs=legs.replace(/<polygon[^>]*><\/polygon>/g,'');
  const bl=((t+ph*1.7)%3.4)<.12?.15:1, joy=/playing|cheering|waving/.test(mood)&&!bad, wow=mood=='surprised';
  const eye=joy?P('M76 56Q80 51 84 56','#1B1B1F',2.6):`<ellipse cx="80.5" cy="55" rx="${wow?3.6:2.7}" ry="${(wow?4.6:3.3)*bl}" fill="#1B1B1F"/>`;
  const brow=P(bad?'M74 46L87 50':/puzzled|shrug/.test(mood)?'M74 48L87 44':wow?'M74 45Q80 41 87 45':'M74 48Q80 45 87 48',L.hair,2.6);
  const mouth=joy?`<path d="M76 64H89Q87 73 80 72Q76 70 76 64Z" fill="#7F1D1D"/>`:wow?`<ellipse cx="84" cy="68" rx="3.2" ry="4.4" fill="#7F1D1D"/>`:P(bad?'M78 69Q83 64 88 67':/puzzled|shrug/.test(mood)?'M78 68L88 66':'M77 66Q82 70 88 66','#1B1B1F',2.4);
  const mask=who=='cheater'?`<path d="M46 45L93 45L92 60Q84 65 76 60L46 55Z" fill="#0B0B0D"/><ellipse cx="82" cy="53" rx="3" ry="${3*bl}" fill="#fff"/>`:'';
  const nod=S(t*1.5+ph)*1.8+(bad?5:/puzzled/.test(mood)?-5:0), sway=S(t*2.1+ph)*1.2+(mood=='playing'||bad?S(t*6+ph)*1:0)+(mood=='waving'?S(t*7)*4:0)+(mood=='cheering'?S(t*8+ph)*5:0);
  const pad=/playing|annoyed/.test(mood)?`<g transform="translate(${268+S(t*8+ph)*1.5},${136+S(t*9+ph)*1.5}) rotate(${-8+S(t*5+ph)*4}) scale(.5)"><g transform="translate(-200,-390)">${PADART}</g></g>`:'';
  const hd=`<g transform="translate(82,0) rotate(${nod} 62 80)">${dye(HUM.head[L.head],m)}${mask}${mask?'':eye+brow}${mouth}</g>`;
  const up=`<g transform="rotate(${sway} 130 190)">${hd}<g transform="translate(22,82)">${dye(HUM.torso[top],cloth)}</g>${pad}</g>`;
  const hop=mood=='cheering'?Math.abs(S(t*6+ph))*22:0, d=(o.flip?-1:1)*L.dir, H=sit?353:426, k=s*(sit?1.1:1.13);
  return (sit?'':el0(x,y,105*s))+g(`<g transform="translate(-140,${-H})"><g transform="translate(0,187)">${dye(legs,pants)}</g>${up}</g>`,`translate(${x},${y-hop}) scale(${d*k},${k})`,o.o??1)}
const el0=(x,y,w)=>`<ellipse cx="${x}" cy="${y}" rx="${w}" ry="${w*.11}" fill="#000" opacity=".22"/>`;
const PADART=ASSETS.gamepad.b.replace(/ (id|data-pivot)="[^"]*"/g,'').replace(/<g transform="translate\(-300,-770\) scale\(2.5\)">/,'<g>');
const bez=(p,k)=>{const u=1-k;return p.length==3?[u*u*p[0][0]+2*u*k*p[1][0]+k*k*p[2][0],u*u*p[0][1]+2*u*k*p[1][1]+k*k*p[2][1]]:[lerp(p[0][0],p[1][0],k),lerp(p[0][1],p[1][1],k)]};
const pd=p=>p.length==3?`M${p[0]}Q${p[1]} ${p[2]}`:`M${p[0]}L${p[1]}`;
const draw=(p,col,w,k,e='')=>k<=0?'':(col==LINE?'':P(pd(p),'#00000055',w+10,`pathLength="1" stroke-dasharray="${k} 2"`))+P(pd(p),col,w,`pathLength="1" stroke-dasharray="${k} 2" ${e}`);
const dots=(p,col,w,k,t=0)=>{let o='';const n=26;for(let i=0;i<n;i++){const f=((i+t*3)%n)/n;if(f<=k){const q=bez(p,f);o+=C(q[0],q[1],w+4,'#00000066')+C(q[0],q[1],w,col)}}return o};
const pkt=(n,p,k,s=.55,e={})=>k<=0||k>=1?'':(q=>A(n,q[0],q[1],s*Math.min(1,k*8,(1-k)*8),e))(bez(p,k));
const bg=(n,x=0,y=0,s=1)=>g(ASSETS[n].b.replace(/ (id|data-pivot)="[^"]*"/g,''),`translate(${960+x},${540+y}) scale(${s}) translate(-960,-540)`);
// a flat, colourful set: sky, sun, two rows of houses, floor
const SETS={plum:['#5B3FA6','#6D4FBF','#4A3190','#3A2675'],teal:['#0E7490','#1489A8','#0B6079','#084B5F'],rust:['#B4532A','#C96A3D','#994321','#7A3318'],rose:['#A8325A','#C04470','#8C2749','#6F1C38'],green:['#15803D','#1F9A4C','#11682F','#0C5025'],navy:['#2B3F8C','#3851AB','#223372','#19275A']};
const grid=(t,n='plum')=>{const [a,b,c,d]=SETS[n]; let o=R(0,0,1920,1080,a)+C(1500,300,330,b,'opacity=".55"')+C(1500,300,220,b); const rnd=i=>{const v=S(i*127.1)*43758.5;return v-Math.floor(v)};
  for(let i=0;i<13;i++){const h=170+rnd(i+3)*260,x=i*155-40-(t*3)%30;o+=R(x,940-h,140,h,b,8,'opacity=".6"')} 
  for(let i=0;i<11;i++){const h=90+rnd(i+31)*190,x=i*185-30-(t*6)%60;o+=R(x,940-h,150,h,c,8);for(let k=0;k<Math.floor(h/60);k++)for(let m=0;m<3;m++)if(rnd(i*9+k*3+m)>.45)o+=R(x+24+m*38,940-h+24+k*56,24,30,'#FDE68A',4,'opacity=".5"')}
  return o+R(0,930,1920,150,d)+R(0,930,1920,12,c)};
const burst=(t,k=1)=>R(0,0,1920,1080,k<1?'#2A1463':'#5B21B6')+g(Array.from({length:24},(_,i)=>{const a=i*PI/12+t*.05;return `<path d="M960 540L${960+1500*Math.cos(a)} ${540+1500*S(a)}L${960+1500*Math.cos(a+.13)} ${540+1500*S(a+.13)}Z" fill="${k<1?'#3B1F85':'#6D28D9'}"/>`}).join(''));
const sky=()=>bg('bg-sky',0,40,1.08).replace('translate(760,-40) scale(0.8)','scale(0)')
const vid=(n,f,x,y,w,h,r=26)=>{const id='v'+(uid++);return `<clipPath id="${id}"><rect x="${x}" y="${y}" width="${w}" height="${h}" rx="${r}"/></clipPath><image clip-path="url(#${id})" href="fr/${n}/${String(f).padStart(4,'0')}.jpg" x="${x}" y="${y}" width="${w}" height="${h}" preserveAspectRatio="xMidYMid slice"/>`};
const title=(t,a,b,s,y=150,z=84,c=W)=>at(960,y+(1-E(t,a,.5))*36,1,T(0,0,s,z,c),win(t,a,b,.35));
const FL=930;                                                        // the floor people stand on
const spin=(x,y,s,t)=>A('lag-spinner',x,y,s,{r:Math.floor(t*10)*45});

// ------------------------------------------------------------------ 1. game night (0 - 17.4), and again at 29.4
function room(t,o={}){return bg('bg-living-room')+A('couch',960,800,1.32)+(o.tv?'':'')}
function s1(t){ const lag=t>10.9; let o=room(t);
  const bx=lerp(-250,640,E(t,.5,1)), ax=lerp(2170,1280,E(t,1,1));
  const m=lag?'annoyed':t>3.3?'playing':'idle', hop=(a)=>Math.abs(S(cl((t-a)/1)*PI*3))*(1-pr(t,a,1))*34;
  o+=t<3.1?man('bob',m,bx,FL+30-hop(.5),1.12,t,{walk:S(t*9)>0&&t<1.6})+man('alice',m,ax,FL+30-hop(1),1.12,t,{walk:S(t*9)>0&&t<2.1})
    :man('bob',m,600,FL+25-(1-pop(t,3.1,.4))*50,1.3,t,{sit:1})+man('alice',m,1320,FL+25-(1-pop(t,3.1,.4))*50,1.3,t,{sit:1});
  o+=at(960,190,pop(t,3.4)*(1-pr(t,4.7,.3)),T(0,0,'Game night!',130,AM));
  const cs=pop(t,5.2); if(t<11.2){ const f=1-pr(t,10.9,.3);
    o+=g(draw([[640,480],[660,300],[835,235]],BL,10,E(t,8.7,.5),'')+draw([[1280,480],[1260,300],[1085,235]],VI,10,E(t,9,.5)),'',f);
    o+=at(960,215+S(t*2)*6,cs*.95,A('cloud-server',0,0,1),f)+at(960,392,pop(t,5.7),pill(0,0,'Your online server',W,'#000',32),f);
    o+=A('check',712,330,.24*pop(t,9.2),{o:f})+A('check',1208,330,.24*pop(t,9.45),{o:f}) }
  if(lag){ o+=R(0,0,1920,1080,'#000',0,`opacity="${.28*pr(t,10.9,.5)}"`);
    o+=A('exclamation',640,330,.45*pop(t,11.25),{r:S(t*18)*4*(1-pr(t,11.3,1))})+A('exclamation',1280,330,.45*pop(t,11.45),{r:-S(t*18)*4*(1-pr(t,11.3,1))});
    [['Step',12.95,560],['Jump',13.85,960],['Hit',14.95,1360]].forEach(([s,a,x])=>{const l=t>16.0;o+=at(x,150,0,'')+at(x,1010,pop(t,a),pill(0,0,s+(l?': late':''),l?RD:W,'#000',46))});
    o+=g(spin(960,200,.42,t),'',win(t,11.6,17.4)) }
  return o}

// ------------------------------------------------------------------ 2. two screens (17.4 - 29.4)
function s2(t){ let o=grid(t,'navy');
  const D=1.55, a1=17.65, a2=22.1;                    // you walk at a1; your friend at a2; the other screen shows it D later
  const walk=(k,a)=>IO(k,a,1.25);
  const scr=(x,who,lab,col,you,fr,ty)=>{ const w=820,h=560,yy=250; const leg=(m)=>m>0&&m<1?S(m*PI*6)*24:0;
    const b=(n,px,m)=>A(n,px,yy+h-150,.62,{p:{'leg-left':{r:leg(m)},'leg-right':{r:-leg(m)},'arm-left':{r:-leg(m)},'arm-right':{r:leg(m)}}});
    return T(x+w/2,yy-36,lab,46,col)+R(x-12,yy-12,w+24,h+24,'#27272A',34)+R(x,yy,w,h,'#7DD3FC',24)+R(x,yy+h-60,w,60,'#4ADE80',0)+R(x,yy+h-24,w,24,'#4ADE80',24)+b('block-bob',x+lerp(170,400,you),you)+b('block-alice',x+lerp(660,500,fr),fr) };
  const late=t<21.6?pr(t,a1,D)*(t<a1+D?1:0):0;
  o+=scr(90,'you','Your screen',BL,walk(t,a1),walk(t,a2+D))+scr(1010,'fr',"Your friend's screen",VI,walk(t,a1+D+1.2),walk(t,a2));
  // who is ahead, and the wait
  const wait=(a,b,x,s)=>{const v=win(t,a,b+.35,.25);return v<=0?'':g(at(x,900,1,R(-190,-34,380,68,CARD,34)+R(-190,-34,380*pr(t,a,b-a),68,RD,34)+T(0,13,s,36,W,{b:1,w:700})),'',v)};
  o+=wait(a1+.3,a1+D+1.2,1420,'still standing')+wait(a2+.3,a2+D,500,'a beat later');
  if(t<a1+1.6)o+=at(500,900,pop(t,a1),pill(0,0,'▶  forward',BL,'#000',38),1-pr(t,a1+1.3,.3));
  const k=pr(t,25.7,.5); if(k>0){ o+=R(0,0,1920,1080,'#000',0,`opacity="${.86*k}"`)+A('stopwatch',960,400,1.15*pop(t,25.8),{p:{hand:{r:(t-25.8)*200},sweep:{r:(t-25.8)*200}}})+at(960,740,1,T(0,0,'Playing through a delay',100,W),E(t,26.6,.5)) }
  return o}
function s2b(t){ let o=room(t); o+=man('bob','puzzled',600,FL+25,1.3,t,{sit:1})+man('alice','puzzled',1320,FL+25,1.3,t,{sit:1});
  o+=at(960,330,pop(t,32),A('router',0,0,.75,{p:{waves:{o:.5+.5*S(t*7)}}})); 
  o+=draw([[560,190],[1360,190]],G,8,E(t,30.5,.6))+g(P('M560 165V215M1360 165V215',G,8),'',E(t,30.5,.4))+at(960,140,pop(t,30.7),pill(0,0,'Right next to each other',G,'#000',40));
  o+=at(960,530,pop(t,32.5),pill(0,0,'Same network',W,'#000',38)); return o}

// ------------------------------------------------------------------ 3. the round trip (33.9 - 65)
const UP=[[430,640],[520,250],[840,235]], DN=[[1080,235],[1400,250],[1490,640]];
function node(who,mood,x,y,s,t){return man(who,mood,x,y,s,t)}
function s3(t){ let o=grid(t,'plum');
  o+=title(t,34.9,37,'The round trip',560,170);
  const v=pr(t,37,.4); if(v>0&&t<49.2){ const sx=960;
    o+=g(node('bob',t>43&&t<45?'playing':'idle',400,1000,.72,t)+node('alice',t>48.2?'surprised':'idle',1520,1000,.72,t),'',v);
    o+=draw(UP,LINE,8,E(t,41.9,.6))+draw(DN,LINE,8,E(t,42.3,.6))+draw(UP,BL,10,IO(t,43.4,1.9))+draw(DN,AM,10,IO(t,45.9,1.9));
    o+=at(sx,250,pop(t,38.4),A('server-referee',0,0,1.05,{p:{'arm-right':{r:S(t*3)*8},pupils:{x:t<45.5?-5:5}}}))+at(sx,498,pop(t,39),T(0,0,t>40.7?'The referee':'Central server',50,W));
    o+=pkt('packet-move',UP,IO(t,43.4,1.9),.62)+pkt('packet-answer',DN,IO(t,45.9,1.9),.62)+(t>45.2&&t<46?spin(1130,130,.25,t):'');
    o+=at(300,330,E(t,43.6,.4),pill(0,0,'all the way up',BL,'#000',38))+at(1620,330,E(t,46.1,.4),pill(0,0,'all the way back',AM,'#000',38));
    o+=at(1725,640,pop(t,47.9),pill(0,0,'now I see it',AM,'#000',34)) }
  return o}
function s3b(t){ let o=sky(); const n=E(t,49.2,.6), up=[[740,530],[500,150],[960,170]], dn=[[960,170],[1420,150],[1180,530]];
  o+=man('bob',t>58?'annoyed':'idle',750,1010,.95,t)+man('alice',t>58?'annoyed':'idle',1170,1010,.95,t);
  o+=draw(up,W,12,IO(t,51.7,1.6),'')+draw(dn,AM,12,IO(t,54.8,1.6));
  o+=A('cloud-server',960,190+S(t*1.6)*6,1.1*pop(t,52.4));
  o+=pkt('packet-move',up,IO(t,51.8,1.9),.5)+pkt('packet-answer',dn,IO(t,54.9,1.9),.5);
  o+=at(390,330,pop(t,52.9),pill(0,0,'the long way round',W,'#000',44));
  o+=at(960,560,pop(t,50.2)*(1-pr(t,51.6,.2)),pill(0,0,'side by side',G,'#000',40));
  return o}
function s3c(t){ let o=grid(t,'rust'); const far=IO(t,59.3,1.6), sx=lerp(900,1620,far), k=pr(t,60.8,2.2);
  o+=man('bob','annoyed',170,760,.72,t)+man('alice','annoyed',400,760,.72,t,{flip:1});
  o+=draw([[590,500],[sx-150,500]],LINE,8,1); const c=((t-58.6)%2.6)/2.6; o+=pkt(c<.5?'packet-move':'packet-answer',[[590,500],[sx-150,500]],c<.5?c*2:2-c*2,.42);
  o+=A('server',sx,480,.95)+at(1090,410,1,T(0,0,'far away',54,MU),E(t,59.7,.5));
  const w=[[80,G,'80 ms up'],[51,BL,'51 ms at the server'],[90,AM,'90 ms back']]; let x=230; const sc=1460/221;
  o+=g(T(230,846,'Measured in our test',30,MU,{a:'start',b:1})+T(1690,846,Math.round(221*k)+' ms',64,W,{a:'end'}),'',pr(t,60.6,.4));
  let done=221*k; w.forEach(([ms,col,l])=>{const q=cl(done/ms);done-=ms;o+=R(x,880,ms*sc*q-6,92,col,16)+(q>=1?T(x+ms*sc/2-3,938,l,ms<60?28:34,'#000',{b:1,w:700}):'');x+=ms*sc}); return o}

// ------------------------------------------------------------------ 4. why not host it yourself (65 - 93)
function s4(t){ let o=room(t); const l=t>69.4;
  o+=man('bob',t>73?'idle':'shrug',480,FL+30,1.1,t)+man('alice','idle',1500,FL+30,1.1,t);
  o+=A('question',480,150,.36*pop(t,66.4)*(1-pr(t,69.3,.3)));
  o+=at(960,560,pop(t,71.6),A('laptop',0,0,1.35)+g(A('server',0,-60,.34),'',1))+at(960,250,pop(t,72.2),pill(0,0,'Your own laptop',W,'#000',42));
  if(t>73.2)o+=draw([[640,560],[770,560]],G,14,E(t,74.1,.4))+draw([[1150,560],[1350,560]],G,14,E(t,74.3,.4))+at(960,820,pop(t,74.2),pill(0,0,'right next to you',G,'#000',42)); return o}
function s4b(t){ let o=grid(t,'teal'); const off=t>80;
  o+=at(960,500,1,A('laptop',0,0,1.25,{o:off?.45:1}))+A('map-pin',960,255-Math.abs(S((t-77)*3))*14*(1-pr(t,78,.6)),.5*pop(t,76.9))+at(960,775,1,T(0,0,'One computer, one place',62,W),win(t,77.3,79.7));
  if(off){ o+=at(960,500,pop(t,80.1),pill(0,0,'offline',RD,'#000',40));
    o+=at(350,470,pop(t,79.7),man('bob','puzzled',0,250,.85,t))+at(350,850,pop(t,80.2),T(0,0,'away from your PC',44,W));
    o+=at(1560,470,pop(t,81.6),A('house',0,-20,1.15)+man('alice','puzzled',215,290,.62,t))+at(1560,850,pop(t,82.7),T(0,0,'at their own house',44,W));
    o+=draw([[540,480],[720,480]],RD,10,E(t,83.6,.3),'')+draw([[1340,480],[1200,480]],RD,10,E(t,83.6,.3))+A('cross',630,480,.32*pop(t,84))+A('cross',1270,480,.32*pop(t,84.15)) }
  return o}
function s4c(t){ let o=sky(); o+=A('cloud-server',960,250+S(t*1.6)*8,1.45*pop(t,85.2))+at(960,520,pop(t,86.3),pill(0,0,'Online from anywhere',W,'#000',46));
  [['house',330,87.7,'your home',BL],['house',960,89.2,"your friend's place",VI],['globe',1590,90.8,'wherever you are',G]].forEach(([n,x,a,l,c],i)=>{ const p=[[x,620],[(x+960)/2,i==1?590:520],[960+(x-960)*.24,i==1?570:380]];
    o+=draw(p,W,10,E(t,a+.3,.5))+at(x,770,pop(t,a),A(n,0,0,.8))+at(x,970,pop(t,a+.15),pill(0,0,l,c,'#000',38))+pkt('packet-move',p,((t-a)*.6)%1*(t>a+.8?1:0),.28) }); return o}

// ------------------------------------------------------------------ 5. fair play (93 - 125.2)
function s5(t){ let o=t<98.8?burst(t):grid(t,'rose');
  if(t<98.8){ o+=title(t,94,96,'And there\u2019s another reason',560,110); const k=E(t,96.2,.5);
    if(t>96) o+=man('bob','idle',420,1000,1.15,t,{o:k})+man('alice','idle',760,1000,1.15,t,{o:k,flip:1})+at(1400+(1-k)*700,1010,1,man('cheater','idle',0,0,1.35,t,{flip:1}))+at(1400,130,pop(t,97.6),pill(0,0,'does not play fair',RD,'#000',48)); return o }
  const hp=t>104.1; o+=man('cheater','playing',430,960,1.2,t)+at(960,470,pop(t,99.4),A('laptop',0,0,1.2)+A('server',0,-55,.3))+at(960,730,pop(t,101),T(0,0,'runs the whole game',50,W));
  const sc=(x,y,n,v,c)=>R(x,y,470,86,CARD,18)+T(x+28,y+56,n,38,W,{a:'start',b:1})+T(x+442,y+58,v,44,c,{a:'end'});
  o+=g(sc(1330,250,'Bob','12',W)+sc(1330,350,'Alice','14',W)+sc(1330,450,'Cheater',hp?String(Math.round(lerp(9,9999,pr(t,104.2,.7)))):'9',hp?RD:W),'',E(t,101.4,.5));
  o+=at(1565,205,E(t,101.4,.5),T(0,0,'Score',42,MU));
  o+=g(man('bob','shrug',1430,990,.66,t)+man('alice','puzzled',1700,990,.66,t),'',E(t,105.2,.4)); return o}
function s5b(t){ let o=grid(t,'teal'); const c=t>113.6;
  const sx=IO(t,113.4,.7);
  o+=at(960,lerp(420,270,sx),pop(t,107.7)*lerp(1.5,1,sx),A('server-referee',0,0,1,{p:{'arm-right':{r:S(t*4)*9}}}));
  o+=at(960,800,1,T(0,0,'A referee who isn\u2019t playing',84,W),win(t,110.9,113.6));
  if(c){ [['bob',360,BL,114],['alice',960,VI,114.2],['cheater',1560,RD,114.4]].forEach(([w,x,col,a],i)=>{ const pth=[[x,600],[x,440],[960+(x-960)*.2,330]];
      if(i!=1)o+=draw(pth,LINE,8,E(t,a,.5)); else o+=draw([[960,600],[960,500]],LINE,8,E(t,a,.5));
      o+=at(x,1010,pop(t,a),(w=='cheater'?man('cheater','playing',0,0,.68,t,{flip:1}):man(w,'playing',0,0,.68,t)));
      const ok=i<2; o+=i!=1?pkt('packet-move',pth,pr(t,116.1+i*.1,.9),.4):''; o+=A(ok?'check':'cross',x+150,650,.3*pop(t,117.2+i*.15)) });
    o+=at(1560,250,0,'')+A('scales',1600,200,.62*pop(t,114.8),{p:{beam:{r:S(t*2.5)*5}}})+at(320,200,pop(t,114.9),T(0,0,'Same rules',64,AM))+at(320,270,pop(t,117.3),T(0,0,'for every move',44,W)) }
  return o}
function s5c(t){ let o=sky(); o+=A('globe',960,560,1.75*pop(t,118.7),{p:{land:{x:S(t*.8)*8}}})+A('cloud-server',960,230+S(t*1.6)*8,1.2*pop(t,119.6));
  o+=at(960,985,pop(t,120.7),pill(0,0,'Hosted  ·  Neutral',W,'#000',50));
  o+=man('bob','cheering',330,960,1.05,t,{o:E(t,122.1,.4)})+man('alice','cheering',1590,960,1.05,t,{o:E(t,122.3,.4)});
  o+=at(330,200,pop(t,122.6),pill(0,0,'Join from anywhere',G,'#000',40))+at(1590,200,pop(t,124.1),pill(0,0,'Honest game',G,'#000',40)); return o}

// ------------------------------------------------------------------ 6. the question (125.2 - 134.2)
function s6(t){ let o=grid(t,'navy'); const u=[[380,760],[420,250],[800,240]], d=[[1120,240],[1500,250],[1540,760]];
  const q=t>129.6; const f=pr(t,131.4,.5);
  o+=g(draw(u,RD,14,E(t,127.7,.7))+draw(d,RD,14,E(t,128.1,.7)),'',1-.75*f);
  o+=A('server',960,250,.95)+man('bob',q?'puzzled':'annoyed',360,1040,.6,t)+man('alice',q?'puzzled':'annoyed',1560,1040,.6,t);
  if(!q){const k=((t-128.6)*.6)%1; if(t>128.6)o+=pkt('packet-move',u,cl(k*2),.45)+pkt('packet-answer',d,cl(k*2-1),.45)}
  o+=at(960,640,1,T(0,0,t>127.8?'The round trip':'One problem',150,t>127.8?RD:W),win(t,125.5,129.8));
  if(q){ o+=at(960,640,1,T(0,0,'Skip the wait',130,G),E(t,131.2,.4))+at(960,780,1,T(0,0,'without skipping the server',72,BL),E(t,132.6,.4))+dots([[520,900],[1400,900]],G,8,E(t,131.6,.8),t);
    o+=C(960,250,170+S(t*5)*8,'none',`stroke="${BL}" stroke-width="8" opacity="${E(t,133.2,.4)}"`) }
  return o}

// ------------------------------------------------------------------ 7. the idea (134.2 - 159)
function s7(t){ let o=grid(t,'plum'); const u=[[420,600],[480,240],[810,225]], d=[[1110,225],[1440,240],[1500,600]], di=[[560,720],[1360,720]];
  o+=title(t,134.4,136.2,'Here\u2019s the idea',560,150,G); const v=pr(t,136,.4); if(!v)return o;
  const seen=t>144.9, wrong=t>154, fix=t>155.7; const jump=Math.abs(S(cl((t-145)/.9)*PI))*60*(t>145?1:0);
  o+=g(A('server',960,235,1)+T(960,470,'Server',44,W),'',v)+g(T(960,1040,'',1),'',0);
  o+=draw(u,LINE,8,v)+draw(d,LINE,8,v);
  const act=t>136.2&&t<139?'playing':'playing';
  o+=man('bob',act,400,1010,.78,t,{o:v})+at(0,-jump*.5,1,man('alice',seen&&!wrong?'surprised':wrong?(fix?'idle':'puzzled'):'playing',1520,1010,.78,t,{o:v}));
  // each beat: the move goes up, the preview straight across, the answer comes down
  const beat=(a,b,c,e)=>pkt('packet-move',u,IO(t,a,1.6),.6)+(b?pkt('packet-preview',di,IO(t,b,.75),.62):'')+(c?pkt(e||'packet-answer',d,IO(t,c,1.5),.6):'');
  o+=draw(u,BL,10,IO(t,136.8,1.6)); if(t>=142.4)o+=dots(di,G,8,E(t,142.4,.9),t); o+=draw(d,AM,10,IO(t,147.4,1.4));
  o+=beat(136.9,0,0)+(t>140.5?pkt('packet-move',u,IO(t,141.3,1.7),.6)+pkt('packet-preview',di,IO(t,143.0,1.2),.68):'')+pkt('packet-answer',d,IO(t,147.6,1.6),.6);
  o+=at(960,628,pop(t,142.5),pill(0,0,'preview',G,'#000',40),t<151?1:1-pr(t,151,.3))+at(1725,560,pop(t,145.4),pill(0,0,'right away!',G,'#000',40),1-pr(t,149.2,.3));
  o+=at(1690,330,pop(t,148.2),pill(0,0,'the real answer',AM,'#000',36),1-pr(t,150.9,.3))+at(270,330,pop(t,137.4),pill(0,0,'every move',BL,'#000',36),1-pr(t,150.9,.3));
  const cardx=(a,b,ic,h,s,c)=>{const q=win(t,a,b,.3);return q<=0?'':at(960,690,lerp(.9,1,q),R(-330,-120,660,240,CARD,34,`stroke="${c}" stroke-width="6"`)+A(ic,-215,0,.42*pop(t,a+.15))+T(-90,-12,h,66,W,{a:'start'})+T(-90,58,s,42,c,{a:'start',b:1,w:600}),q)};
  o+=cardx(151.3,153.9,'check','Right?','nothing changes',G)+cardx(154.1,156.6,'cross','Wrong?','corrected',RD);
  if(t>156.6)o+=R(0,0,1920,1080,'#000',0,`opacity="${.72*pr(t,156.6,.3)}"`)+A('server-referee',960,360,1.35*pop(t,156.8))+at(960,810,lerp(2.2,1,E(t,157.7,.22)),A('final-say-stamp',0,0,1.5),pr(t,157.7,.12));
  return o}

// ------------------------------------------------------------------ 8. the name (159 - 179.1)
function s8(t){ let o=R(0,0,1920,1080,'#000'); 
  if(t<165){ o+=burst(t,.5);
    o+=A('lmp-mask',960,250,1.15*pop(t,160.4),{r:S(t*2)*3});
    [['Latency',161.05],['Masking',161.8],['Protocol',162.35]].forEach(([s,a],i)=>{o+=at(960,560+i*165+(1-E(t,a,.35))*50,1,T(0,0,s,180,i==1?G:W),E(t,a,.3))}); return o }
  if(t<171.9){ o=grid(t,'navy'); const y=300, m=IO(t,167.4,.9), k=E(t,165.6,.8);
    o+=T(200,200,'The delay is still there',62,W,{a:'start'})+R(200,y-45,1520*k,120,RD,24)+g(T(960,y+32,'1 round trip',48,'#000',{b:1,w:700}),'',k);
    if(m>0)o+=at(0,(1-m)*-420,1,R(190,y-65,1540,160,'#064E3B',30,`stroke="${G}" stroke-width="8"`)+A('lmp-mask',960,y+15,.5),pr(t,167.4,.3));
    const pp=[[420,800],[1500,800]], L=E(t,169.1,.5), kk=((t-169.3)*.9)%1;
    o+=man('bob','playing',300,1000,.68,t)+man('alice','playing',1620,1000,.68,t)+draw([[330,560],[380,470],[830,480]],LINE,8,1)+draw([[1090,480],[1540,470],[1590,560]],LINE,8,1)+A('server',960,510,.5);
    o+=dots(pp,G,8,L,t)+(t>169.3?pkt('packet-preview',pp,kk,.55):'')+at(960,920,pop(t,170.7),T(0,0,'a shorter path',56,G)); return o }
  o=grid(t,'teal'); const ly=[['Your game or app',W,'#27272A',172.1],['LMP','#000',G,173.1],['Network',W,'#1E3A5F',172.3]]; const sx=IO(t,175.3,.7)*-440;
  ly.forEach(([s,c,f,a],i)=>{const y=340+i*200; o+=at(960+sx+(i==1?(1-E(t,a,.5))*900:0),y+(i==1?0:(1-E(t,a,.4))*60),1,R(-390,-80,780,160,f,28)+T(0,24,s,i==1?84:58,c),E(t,a,.3))});
  if(t>175.3){ const q=E(t,176.8,.5),q2=E(t,177.7,.5); o+=T(1400,190,'Easy to plug in',62,W,{e:`opacity="${E(t,175.8,.4)}"`});
    o+=at(1400,430+(1-q)*60,1,vid('alice',100,-300,-170,600,340)+T(0,-190,'',1),q)+at(1400,815+(1-q2)*60,1,vid('net',1+Math.floor((t-177)*30)%285,-300,-170,600,340),q2);
    o+=at(1185,560,pop(t,177),pill(0,0,'Games',W,'#000',34))+at(1185,945,pop(t,178.0),pill(0,0,'Apps',W,'#000',34)) }
  return o}

// ------------------------------------------------------------------ 9. the real thing (179.1 - 217.6)
const VW=842,VH=900;
// which recorded second of Alice's screen is on show at film second t
function aliceT(t){ if(t<194.5)return 1.0+((t-186)*.1); if(t<197.2)return lerp(3.05,3.62,pr(t,194.7,1.9)); if(t<204.2)return 3.62; if(t<207.2)return lerp(3.62,5.1,pr(t,204.3,2.6)); if(t<210.65)return 5.1; const u=(t-210.9)/6.4; return lerp(5.35,7.6,cl(u)) }
function s9(t){ let o=R(0,0,1920,1080,'#000'); const cf=x=>cl(Math.round(x*30)+1,1,318);
  if(t>=186.3)o=grid(t,'navy'); if(t<182.3){ const z=1.02+.05*pr(t,179.1,3.2); o+=at(960,540,z,vid('alice',cf(1+(t-179.1)*.3),-960,-540,1920,1080,0))+R(0,0,1920,1080,'#000',0,'opacity=".42"');
    o+=at(960,230,1,T(0,0,'LMP inside Minecraft',150,W),E(t,180,.5))+at(960,330,1,T(0,0,'a real recording of the mod',50,G,{b:1,w:600}),E(t,181,.5)); return o }
  if(t<186.3){ o=grid(t,'rust'); const k=pr(t,183.5,1.5); o+=A('server',560,520,1.5,{p:{'led-1':{o:.4+.6*S(t*9)}}})+A('stopwatch',1350,430,1.35*pop(t,182.6),{p:{hand:{r:360*k},sweep:{o:.0}}})+at(1350,790,1,T(0,0,'+ '+Math.round(1000*k)+' ms',140,AM),E(t,183.4,.3))+at(960,960,1,T(0,0,'Server slowed down on purpose',58,W),E(t,183.1,.4)); return o }
  // Bob's screen left, Alice's right; then Alice's grows
  const big=IO(t,196.6,.8)*(1-IO(t,210.7,.01)), lk=E(t,186.6,.5), rk=E(t,188.8,.5);
  const h=lerp(800,960,big), w=h*VW/VH, ax=lerp(1031,560,big), ay=lerp(130,60,big), f=aliceT(t);
  if(big<1)o+=g(vid('bob',cl(Math.round((4.2+((t-186)%1.6))*30),1,200),140-big*300,130,800*VW/VH,800),'',lk*(1-big))+at(514,96,1,T(0,0,'Bob\u2019s screen',56,BL),lk*(1-big));
  o+=g(vid('alice',cf(f),ax,ay,w,h),'',rk)+at(ax+w/2,96,1,T(0,0,'Alice\u2019s screen',56,VI),rk*(1-big));
  // picture coordinates of the recording's 842 x 900 frame
  const X=x=>ax+x*w/VW, Y=y=>ay+y*h/VH;
  const tag=(x,y,tx,ty,s,sub,c,q,al)=>q<=0?'':g(P(`M${x} ${y}L${tx} ${ty}`,c,6)+C(x,y,10,c)+T(tx+(al=='end'?-20:20),ty-4,s,46,c,{a:al})+T(tx+(al=='end'?-20:20),ty+42,sub,32,W,{a:al,b:1}),'',q);
  if(t>190.3&&t<194.5){ const q=win(t,190.5,194.5); o+=g(R(X(368),Y(380),X(478)-X(368),Y(612)-Y(380),'none',10,`stroke="${CY}" stroke-width="${8+S(t*6)*3}"`),'',q)+at(X(421),Y(700),pop(t,191.1),pill(0,0,'where the server last saw Bob',CY,'#000',32),q) }
  if(t>195.6&&t<197)o+=at(X(421),Y(760),pop(t,195.6),pill(0,0,'already moving',G,'#000',40),1-pr(t,196.6,.3));
  const m=POS(f);
  if(big>.95&&t<210.6){ const q=pr(t,197.5,.4);
    o+=tag(X(m.bob)-34,Y(480),470,360,'Bob, right now','from the preview',G,q,'end');
    if(t<204.2)o+=tag(X(m.box)+34,Y(440),1490,360,'Server\u2019s position','one second behind',CY,E(t,198.6,.4)*(1-pr(t,203.9,.3)),'start');
    // the way the preview takes
    if(t<202.5){ const pp=[[120,850],[480,850]]; o+=g(T(300,790,'Bob\u2019s computer to hers',34,W,{b:1})+dots(pp,G,7,E(t,198.4,.6),t)+pkt('packet-preview',pp,((t-198.6)*.8)%1*(t>198.6?1:0),.42),'',win(t,198,202.5)) }
    if(t>203.5){ o+=g(tagless(t),'',E(t,203.6,.3)) } }
  if(t>=210.6){ const q=E(t,211.4,.4); o+=at(960,1010,1,pill(0,0,t<214.6?'One second of delay, still there':'Alice never feels it',t<214.6?AM:G,'#000',50),t<214.6?q:E(t,214.7,.35)); }
  return o}
function tagless(t){ const row=(y,ic,a,s,sub,c)=>at(1500,y,pop(t,a),A(ic,55,0,.26)+T(125,2,s,46,W,{a:'start'})+T(125,44,sub,32,c,{a:'start',b:1,w:600}));
  return at(1500,330,E(t,203.6,.3),T(0,0,'The real answer',52,AM,{a:'start'})+T(0,48,'arrives a second later',34,W,{a:'start',b:1}))+(t>207?row(500,'check',207.3,'Right','keep it',G):'')+(t>209?row(660,'cross',209.2,'Wrong','correct it',RD):'')}
// where Bob and the cyan box are in the recording (x of 842), measured from its frames
const KEY=[[0,424,421],[3.17,426,421],[3.33,372,421],[3.5,310,421],[3.67,216,421],[3.83,167,421],[4,114,421],[4.17,107,395],[4.33,105,317],[4.5,107,280],[4.67,106,198],[4.83,106,126],[5,104,114],[5.33,108,111],[5.5,135,111],[5.67,154,111],[5.83,221,111],[6,336,111],[6.33,402,111],[6.5,394,135],[6.67,394,204],[6.83,393,293],[7,393,333],[7.33,395,421],[11,395,421]];
function POS(f){let i=KEY.findIndex(k=>k[0]>f);if(i<1)return{bob:KEY[0][1],box:KEY[0][2]};const a=KEY[i-1],b=KEY[i],k=(f-a[0])/(b[0]-a[0]);return{bob:lerp(a[1],b[1],k),box:lerp(a[2],b[2],k)}}

// ------------------------------------------------------------------ 10. the code, and goodbye (217.6 - end)
function s10(t){ let o=grid(t,'plum'); const q=IO(t,226.3,.8);
  if(q<1){ const n=1+Math.floor((t-217.6)*30)%285, k1=E(t,219.3,.5), k2=E(t,221.1,.5);
    o+=g(title(t,218,240,'All of it is open',140,96)+at(520,(1-k1)*60,1,vid('alice',cl(Math.round((2.2+((t-217.6)%5.2))*30),1,318),-400,220,800,640)+T(0,940,'The Minecraft mod',56,G),k1)
      +at(1400,(1-k2)*60,1,vid('srv',n,-400,220,395,640)+vid('net',n,5,220,395,315)+vid('obs',n,5,545,395,315)+T(0,940,'The sample GPUI app',56,BL),k2)
      +'',`translate(${-q*400},0)`,1-q) }
  if(q>0){ const e=E(t,231.3,.7), x=lerp(960,1430,e), sz=lerp(560,500,e), y=lerp(230,190,e);
    o+=g(R(x-lerp(520,440,e),y-40,lerp(1040,880,e),sz+215,'#1A1033',40)+R(x-sz/2,y,sz,sz,'#fff',28)+g(`<path d="${QR.path}" fill="#000"/>`,`translate(${x-sz/2+48},${y+48}) scale(${(sz-96)/QR.size})`)+T(x,y+sz+76,'Scan to view the code',50,W)+T(x,y+sz+134,'github.com/mmujtabamain/latency-masking-protocol',lerp(40,34,e),'#BFDBFE',{b:1}),'',q)+at(960,150,1,T(0,0,'Get the code',96,W),q*(1-e));
    if(e>0)o+=g(A('lmp-mask',520,190,.55)+T(520,390,'Latency Masking',104,W)+T(520,490,'Protocol',104,G)+man('bob',t>235?'waving':'idle',380,1010,.78,t)+man('alice',t>235?'waving':'idle',680,1010,.78,t),'',e)+at(520,560,0,'') }
  return o+R(0,0,1920,1080,'#000',0,`opacity="${pr(t,240.3,.7)}"`)}

const SC=[[0,s1],[17.35,s2],[29.45,s2b],[33.95,s3],[48.75,s3b],[58.45,s3c],[65.1,s4],[75.25,s4b],[84.85,s4c],[93.2,s5],[106.95,s5b],[118.55,s5c],[125.35,s6],[134.2,s7],[158.95,s8],[179.1,s9],[217.6,s10]];
const cam=(i,t)=>{const [a,f]=SC[i]; if(f==s9||f==s10)return f(t); const z=1+.035*cl((t-a)/((SC[i+1]||[DUR])[0]-a)); return g(f(t),`translate(960,560) scale(${z}) translate(-960,-560)`)};
function render(t){ uid=0; let i=SC.length-1; while(SC[i][0]>t)i--; const [a,f]=SC[i]; let o=cam(i,t); const k=(t-a)/.4;
  if(i&&k<1){ const r=io(cl(k))*1120; o=cam(i-1,t)+`<clipPath id="wipe"><circle cx="960" cy="540" r="${r}"/></clipPath><g clip-path="url(#wipe)">${o}</g>` }
  return R(0,0,1920,1080,'#000')+o+(t<.4?R(0,0,1920,1080,'#000',0,`opacity="${1-t/.4}"`):'') }
const cache={};
async function seek(t){ const h=render(t); const s=document.getElementById('s');
  for(const u of new Set([...h.matchAll(/href="(fr[^"]+)"/g)].map(m=>m[1]))) if(!cache[u]){ const im=new Image(); im.src=u; await im.decode(); cache[u]=im; const ks=Object.keys(cache); if(ks.length>40)delete cache[ks[0]] }
  s.innerHTML=h; await Promise.all([...s.querySelectorAll('image')].map(i=>i.decode?i.decode().catch(()=>0):0)); }
