// ---------- sets ----------
const stars=(n,h,t,s=0)=>Array.from({length:n},(_,i)=>C(rnd(i+s)*W,rnd(i*3+s+1)*h,1.4+rnd(i+7)*2.2,'#fff',`opacity="${(.35+.5*Math.abs(sin(t*1.3+i))).toFixed(2)}"`)).join('');
const skyline=(y,f,s,o={})=>{let q='',x=-20,i=s;while(x<W+20){const w=70+rnd(i)*110,h=(o.h||120)+rnd(i+5)*(o.v||200);q+=R(x,y-h,w,h+4,f);if(o.lit)for(let a=0;a<Math.floor(w/26)-1;a++)for(let b=0;b<Math.floor(h/36)-1;b++)if(rnd(a*7+b*13+i)>.55)q+=R(x+16+a*26,y-h+18+b*36,11,16,o.lit,2,'opacity=".7"');x+=w+4;i++}return q};
// the living room, facing the couch. on: lamp and string lights 0..1
function livingBack(t,o={}){const l=o.on??1;let s=R(0,0,W,780,'#2A3A66')+Array.from({length:17},(_,i)=>R(i*120,0,60,640,'#2F4070','','opacity=".55"')).join('')+R(0,632,W,14,'#1D2A4D')+R(0,646,W,134,'#223057')+Array.from({length:9},(_,i)=>R(30+i*216,668,186,92,'#273764',6)).join('')+R(0,776,W,304,'#6B4230')+Array.from({length:7},(_,i)=>R(0,800+i*i*7.4+i*10,W,3,'#5A3627')).join('')+Array.from({length:12},(_,i)=>R((i*337)%W,802+(i%5)*46,3,46,'#5A3627')).join('');
  // window
  s+=R(96,118,330,336,'#E9E3D5',10)+clip(114,136,294,300,4,R(114,136,294,300,'#0F1B3D')+g(stars(60,440,t))+em('crescent-moon',330,205,74)+g(skyline(440,'#1B2A57',3,{h:40,v:110,lit:'#F7C65B'})))+R(256,136,10,300,'#E9E3D5')+R(114,280,294,10,'#E9E3D5')+R(80,452,362,20,'#D6CEBB',5)+D('M76 104H446','none','#8A6B46',12)+D('M92 108Q150 260 88 462H70V108Z','#D9654B')+D('M430 108Q372 260 434 462H452V108Z','#D9654B');
  // shelves
  s+=[[1452,250],[1452,420]].map(([x,y])=>R(x,y,380,16,'#8A5A3C',4)+R(x+30,y+16,10,24,'#6E452C')+R(x+340,y+16,10,24,'#6E452C')).join('');
  const book=(x,y,w,h,f)=>R(x,y-h,w,h,f,3)+R(x+w/2-4,y-h+12,8,14,'#ffffff55');
  s+=book(1470,250,26,84,'#E76F51')+book(1498,250,22,98,'#2A9D8F')+book(1522,250,28,76,'#E9C46A')+book(1552,250,22,90,'#8AB6F9')+em('trophy',1640,204,92)+em('teddy-bear',1756,204,92)+em('potted-plant',1510,368,104)+book(1580,420,24,88,'#C084FC')+book(1606,420,26,72,'#F28482')+at(1634,420,1,book(0,0,24,84,'#84A59D'),9)+em('radio',1744,376,88);
  s+=R(492,190,196,150,'#D9A05B',6)+R(506,204,168,122,'#8CC8FF')+clip(506,204,168,122,0,g(world(W,1080,300,760),'translate(506 204) scale(.0875 .113)')+mc('bob',564,290,1.7,{dir:0})+mc('alice',614,290,1.7,{dir:0}));
  // lamp
  s+=R(1376,300,12,480,'#4B4038',5)+L(1382,782,62,12,'#4B4038')+(l>0?glow(1382,330,420,'#FFC870',.42*l):'')+D('M1330 340L1352 226H1412L1434 340Z',l>.4?'#FFD98A':'#8E7F66');
  // string lights
  const cord=x=>40+34*sin((x%480)/480*PI);s+=D('M'+Array.from({length:61},(_,i)=>`${i*32} ${cord(i*32).toFixed(1)}`).join('L'),'none','#141C33',5);
  for(let i=0;i<25;i++){const x=20+i*78,y=cord(x)+16,k=l*(.7+.3*sin(t*2+i*1.9)),c=['#FFD166','#EF8A62','#7BDFF2','#F28CB1'][i%4];s+=(k>.1?glow(x,y,44,c,.5*k):'')+C(x,y,9,k>.1?c:'#4A5270')}
  if(o.sign!=null){const q=o.sign,f=q<=0?.12:q;s+=g((q>0?glow(960,176,330,'#FF5DA2',.4*q):'')+T(960,196,'GAME NIGHT',84,q>0?'#FFD9EA':'#5A5F86',{st:q>0?'#FF4F9A':'#3B446F',sw:12,ls:4}),'',1)}
  return s}
function couch(){const a='#2F8F8B',b='#246F6D',c='#3BA7A1';return L(960,944,700,46,'#00000030')+L(960,930,720,66,'#C98B5B')+L(960,930,660,54,'#D9A06C')+L(960,930,560,40,'#C98B5B')+R(560,880,34,52,'#4A2E20',6)+R(1326,880,34,52,'#4A2E20',6)+R(520,450,880,330,b,54)+R(538,466,414,280,a,40)+R(968,466,414,280,a,40)+D('M560 500Q750 474 930 500M990 500Q1170 474 1360 500','none',c,8)+R(500,800,920,96,b,26)+R(566,700,390,130,c,30)+R(964,700,390,130,c,30)+R(566,790,390,40,a,20)+R(964,790,390,40,a,20)}
const couchArms=()=>R(462,600,124,296,'#2A807C',50)+R(474,606,100,120,'#3BA7A1',46)+R(1334,600,124,296,'#2A807C',50)+R(1346,606,100,120,'#3BA7A1',46);
const sideTables=t=>at(300,930,1,L(0,60,170,20,'#00000030')+R(-120,-40,22,100,'#5A3725')+R(98,-40,22,100,'#5A3725')+R(-150,-60,300,26,'#8A5A3C',10)+em('popcorn',-60,-118,130)+em('cup-with-straw',64,-112,108))+at(1620,930,1,L(0,60,170,20,'#00000030')+R(-120,-40,22,100,'#5A3725')+R(98,-40,22,100,'#5A3725')+R(-150,-60,300,26,'#8A5A3C',10)+em('pizza',-50,-104,128,-8)+em('french-fries',74,-114,110));
// two friends on the couch; b and a are options for bob and alice
function living(t,b,a,o={}){return livingBack(t,o)+(o.behind||'')+couch()+person('bob',b.ex||'happy',752+(b.x||0),742+(b.y||0),1.18,t,{legs:'sit',hands:'pad',...b})+person('alice',a.ex||'happy',1168+(a.x||0),742+(a.y||0),1.18,t,{legs:'sit',hands:'pad',...a})+couchArms()+sideTables(t)+(o.tv===0?'':vgrad(0,520,W,560,'#7CC4FF','#7CC4FF',0,.10+.05*rnd(Math.floor(t*7))))}
// from behind the couch, looking at the television
function tvRoom(t,pic,o={}){let s=R(0,0,W,H,'#25335C')+Array.from({length:17},(_,i)=>R(i*120+30,0,60,H,'#2A3965','','opacity=".6"')).join('')+glow(960,400,1000,'#7CC4FF',.34);
  s+=R(330,720,1260,120,'#6E452C',12)+R(330,720,1260,22,'#8A5A3C',10)+R(420,760,320,60,'#5A3725',8)+R(1180,760,320,60,'#5A3725',8)+em('video-game',960,776,86)+em('potted-plant',176,640,210)+R(110,740,140,20,'#8A5A3C',6)+em('guitar',1746,620,270,12)+R(440,64,1040,640,'#0C0F16',22)+clip(462,86,996,596,8,g(pic,'translate(462 86)'))+R(760,700,400,26,'#0C0F16',6);
  return s+(o.over||'')+back('bob',700,850,1.35,t)+back('alice',1220,850,1.35,t)+R(150,944,1620,240,'#246F6D',60)+R(170,958,1580,240,'#2F8F8B',50)+D('M230 984H1690','none','#3BA7A1',10)}
// a street at night, one window lit
function street(t,inside){return vgrad(0,0,W,900,'#101B45','#3B3A7A')+stars(90,600,t)+em('full-moon',1540,190,170)+glow(1540,190,300,'#FFE9A8',.3)+skyline(860,'#1C2757',11,{h:120,v:230,lit:'#F7C65B'})+R(0,850,W,230,'#1B2B3A')+R(0,850,W,18,'#2E5C46')+R(0,960,W,120,'#141E2B')+Array.from({length:9},(_,i)=>R(40+i*230,1012,120,10,'#D9C46A',4)).join('')
  +em('deciduous-tree',330,700,340)+em('deciduous-tree',1640,730,290)+em('evergreen-tree',120,760,240)
  // the house
  +R(610,470,700,390,'#D9A06C')+Array.from({length:7},(_,i)=>R(610,500+i*54,700,4,'#C08A58')).join('')+D('M548 484L960 190L1372 484Z','#8E3B46')+D('M548 484L960 190L1372 484','none','#6E2B36',22)+R(1130,220,70,130,'#A5583F')+R(1118,208,94,24,'#7F3F2C')
  +glow(960,628,380,'#FFC870',.5)+R(812,508,296,240,'#F4EBD9',8)+(inside?clip(828,524,264,208,0,g(inside,'translate(960 628) scale(.1926) translate(-960 -540)')):R(828,524,264,208,'#FFC870'))+R(1160,620,110,240,'#6E2B36',8)+C(1250,745,7,AMB)+R(670,560,96,120,'#F4EBD9',6)+R(680,570,76,100,'#3A4A78')+R(560,850,800,14,'#7F5A3B')}
// rows of racks fading back to a lit end wall
function datacentre(t,o={}){const cx=960,cy=430,X=z=>[cx-1150/z,cx+1150/z],T0=z=>cy-560/z,B0=z=>cy+640/z;let s=R(0,0,W,H,'#0E1830')+Y([[0,H],[W,H],[X(7)[1],B0(7)],[X(7)[0],B0(7)]],'#16264A')+Y([[0,0],[W,0],[X(7)[1],T0(7)],[X(7)[0],T0(7)]],'#0B1328')+R(X(7)[0],T0(7),X(7)[1]-X(7)[0],B0(7)-T0(7),'#2A5BB8')+glow(cx,cy+20,520,'#5CC8FF',.55);
  for(let i=0;i<9;i++){const z=1.05*1.28**((i+9-(t*.5*(o.go??0))%1)%9);s+=D(`M${X(z)[0]} ${B0(z)}H${X(z)[1]}`,'none','#2B4684',5/z+1)+R(cx-260/z,T0(z)+20/z,520/z,16/z,'#BFE9FF',4/z,`opacity="${(.35+.5/z).toFixed(2)}"`)}
  for(const d of [0,1])for(let i=5;i>=0;i--){const z1=.86*1.42**i,z2=z1*1.36,x1=X(z1)[d],x2=X(z2)[d],q=(z,v)=>lp(T0(z)+70/z,B0(z)-8/z,v);s+=Y([[x1,q(z1,0)],[x2,q(z2,0)],[x2,q(z2,1)],[x1,q(z1,1)]],i%2?'#1E2D50':'#243560')+Y([[lp(x1,x2,.06),q(z1,.02)],[lp(x1,x2,.94),q(z2,.02)],[lp(x1,x2,.94),q(z2,.98)],[lp(x1,x2,.06),q(z1,.98)]],'#131D38');
    for(let r=0;r<9;r++){const v=.07+r*.105,a=lp(x1,x2,.12),b=lp(x1,x2,.88);s+=Y([[a,q(z1,v)],[b,q(z2,v)],[b,q(z2,v+.07)],[a,q(z1,v+.07)]],'#22315A');for(let k=0;k<4;k++){const m=.2+k*.14,z=lp(z1,z2,m);if(rnd(Math.floor(t*(2+rnd(k+r)*4))+i*31+r*7+k*3+d*91)>.35)s+=C(lp(x1,x2,m),lp(q(z1,v+.035),q(z2,v+.035),m),7/z,k%3==2?AMB:k%2?SRV:PRE)}}}
  return s}
// a stadium pitch
function pitch(t){let s=vgrad(0,0,W,420,'#3D8BFD','#A9D6FF')+R(0,250,W,250,'#3A4568');for(let r=0;r<5;r++){s+=R(0,262+r*46,W,40,r%2?'#46527A':'#404B70');for(let i=0;i<46;i++){const q=rnd(i*5+r*77);if(q<.1)continue;const y=270+r*46-Math.max(0,sin(t*4+q*9))*7;s+=C(i*42+(r%2)*20+10,y,13,['#EBC1A0','#8D5A3B','#C98F6B','#5F3A26'][Math.floor(q*40)%4])+R(i*42+(r%2)*20-6,y+11,32,24,['#EF6F6C','#F4B740','#4CC38A','#5AA9F9','#B58BF8','#F4F4F0'][Math.floor(q*600)%6],9)}}
  s+=R(0,486,W,34,'#22D3EE')+T(480,512,'SAME RULES FOR EVERYONE',26,'#083344',{b:1,w:700,ls:3})+T(1440,512,'SAME RULES FOR EVERYONE',26,'#083344',{b:1,w:700,ls:3});
  s+=R(0,520,W,560,'#3FA34D')+Array.from({length:5},(_,i)=>Y([[960+(i*2-5)*260,520],[960+(i*2-4)*260,520],[960+(i*2-4)*620,1080],[960+(i*2-5)*620,1080]],'#49B558')).join('')+L(960,800,440,120,'none','stroke="#F4F4F0" stroke-width="9"')+D('M0 640H1920','none','#F4F4F0',7);
  return s+[90,1830].map(x=>R(x-10,60,20,440,'#2A3350')+R(x-100,30,200,96,'#2A3350',10)+Array.from({length:8},(_,i)=>C(x-72+(i%4)*48,56+Math.floor(i/4)*44,17,'#FFF6CF')).join('')+glow(x,80,260,'#FFF6CF',.5)).join('')}
// flat rays for statement shots
const rays=(t,a,b,cx=960,cy=540)=>R(0,0,W,H,a)+Array.from({length:14},(_,i)=>{const q=i*2*PI/14+t*.07,w=PI/14;return Y([[cx,cy],[cx+cos(q)*1500,cy+sin(q)*1500],[cx+cos(q+w)*1500,cy+sin(q+w)*1500]],b)}).join('');
const dots=(a,b,t)=>{let s=R(0,0,W,H,a);for(let y=0;y<10;y++)for(let x=0;x<17;x++)s+=C(x*124+(y%2)*62-((t*14)%124),y*122+30,9,b);return s};
// a cheater's room
const den=t=>R(0,0,W,H,'#17142B')+Array.from({length:9},(_,i)=>R(i*220+20,0,150,H,'#1B1834')).join('')+glow(960,520,900,'#8B5CF6',.32)+Array.from({length:40},(_,i)=>R((i*197)%W,((i*331+t*(60+rnd(i)*140))%1180)-60,8,26+rnd(i)*50,'#34D39922',4)).join('')+R(0,860,W,220,'#2A1F3D')+R(0,860,W,16,'#3B2C55');
const table=(y=840,f='#8A5A3C',d='#6E452C')=>R(0,y,W,H-y,d)+R(0,y,W,34,f)+R(0,y+34,W,8,'#00000022');
// an open laptop with a picture in it; (x,y) is the middle of its hinge line
const laptop=(x,y,s,c,o={})=>at(x,y,s,L(0,46,420,26,'#00000035')+R(-330,-420,660,424,'#C9CFDA',26)+R(-312,-404,624,388,'#12161F',14)+clip(-300,-392,600,364,6,g(c,'translate(-300 -392)'))+D('M-330 0H330L402 44Q404 58 388 58H-388Q-404 58 -402 44Z','#DFE4EC')+D('M-404 46H404Q402 60 386 60H-386Q-402 60 -404 46Z','#AAB2C0')+D('M-70 0H70L62 12H-62Z','#AAB2C0'),0,o.o);
