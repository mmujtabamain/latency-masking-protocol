// node shot.mjs stills t1,t2,... outprefix   |   node shot.mjs clip fromFrame toFrame fps out.mp4
import p from 'puppeteer-core';import{spawn}from'child_process';import{writeFileSync}from'fs';
const [mode,...a]=process.argv.slice(2);const b=await p.launch({executablePath:'/usr/bin/chromium',headless:true,args:['--no-sandbox','--allow-file-access-from-files','--disable-gpu','--force-color-profile=srgb']});
const g=await b.newPage();g.on('pageerror',e=>{console.error('PAGE',e.message);process.exitCode=1});await g.setViewport({width:1920,height:1080});await g.goto('file://'+process.cwd()+'/film.html');await g.evaluate(()=>ready());
const snap=async(t,q)=>{try{await g.evaluate(t=>seek(t),t)}catch(e){console.error('AT',t,e.message.split('\n').slice(0,3).join(' '));process.exitCode=1}return Buffer.from(await g.screenshot({type:'jpeg',quality:q,optimizeForSpeed:true}))};
if(mode=='stills'){for(const t of a[0].split(','))writeFileSync(`${a[1]}${String(Math.round(t*100)).padStart(6,'0')}.jpg`,await snap(+t,88))}
else{const[f,e,fps,out]=a;const x=spawn('ffmpeg',['-v','error','-y','-f','image2pipe','-c:v','mjpeg','-r',fps,'-i','-','-c:v','libx264','-threads','3','-preset','medium','-crf','17','-pix_fmt','yuv420p','-r',fps,out],{stdio:['pipe','inherit','inherit']});
for(let i=+f;i<+e;i++){const j=await snap(i/fps,95);if(!x.stdin.write(j))await new Promise(r=>x.stdin.once('drain',r))}x.stdin.end();await new Promise(r=>x.on('close',r))}
await b.close();
