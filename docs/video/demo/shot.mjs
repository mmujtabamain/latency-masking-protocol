// node shot.mjs stills t1,t2,... outprefix    |    node shot.mjs clip from to fps out.mp4   (frame numbers)
import p from 'puppeteer-core';import{spawn}from'child_process';import{writeFileSync}from'fs';
const [mode,...a]=process.argv.slice(2);const b=await p.launch({executablePath:'/usr/bin/chromium',headless:true,args:['--no-sandbox','--allow-file-access-from-files','--disable-gpu','--force-color-profile=srgb']});
const g=await b.newPage();g.on('pageerror',e=>{console.error('PAGE',e.message);process.exitCode=1});await g.setViewport({width:1920,height:1080});await g.goto('file://'+process.cwd()+'/film.html');
await g.evaluate(()=>Promise.all([document.fonts.load('700 20px H'),document.fonts.load('500 20px B'),document.fonts.load('700 20px B')]));
const snap=async(t,q)=>{await g.evaluate(t=>seek(t),t);return Buffer.from(await g.screenshot({type:'jpeg',quality:q,optimizeForSpeed:true}))};
if(mode=='stills'){for(const t of a[0].split(','))writeFileSync(`${a[1]}${String(Math.round(t*10)).padStart(5,'0')}.jpg`,await snap(+t,85))}
else{const[f,e,fps,out]=a;const x=spawn('ffmpeg',['-v','error','-y','-f','image2pipe','-c:v','mjpeg','-r',fps,'-i','-','-c:v','libx264','-threads','3','-preset','medium','-crf','17','-pix_fmt','yuv420p','-r',fps,out],{stdio:['pipe','inherit','inherit']});
for(let i=+f;i<+e;i++){const j=await snap(i/fps,94);if(!x.stdin.write(j))await new Promise(r=>x.stdin.once('drain',r))}x.stdin.end();await new Promise(r=>x.on('close',r))}
await b.close();
