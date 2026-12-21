// Offline shell: network first for the app's own files, cached copy when offline. GitHub API calls are never cached.
const C='training-v16',SHELL=['./','index.html','manifest.webmanifest','icon-192.png','icon-512.png'];
self.addEventListener('install',e=>{e.waitUntil(caches.open(C).then(c=>c.addAll(SHELL)));self.skipWaiting()});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(ks=>Promise.all(ks.filter(k=>k!==C).map(k=>caches.delete(k)))).then(()=>self.clients.claim()))});
self.addEventListener('fetch',e=>{const u=new URL(e.request.url);if(e.request.method!=='GET'||u.origin!==location.origin)return;
 e.respondWith(fetch(e.request).then(r=>{const cp=r.clone();caches.open(C).then(c=>c.put(e.request,cp));return r}).catch(()=>caches.match(e.request).then(r=>r||caches.match('index.html'))))});
// reminders pushed by the GitHub Action in the data repo: shown as a full pop-up that stays until tapped or swiped away
self.addEventListener('push',e=>{let d={};try{d=e.data?e.data.json():{}}catch(x){d={body:e.data&&e.data.text()}}
 e.waitUntil(self.registration.showNotification(d.title||'Training reminder',{body:d.body||'',tag:d.tag||'rem',renotify:true,requireInteraction:true,vibrate:[300,120,300,120,300],icon:'icon-192.png',badge:'icon-192.png',data:{url:d.url||'./'}}))});
// tapping a notification brings the app to the front; reminders can open a screen (e.g. ./#weigh opens the weigh-in)
self.addEventListener('notificationclick',e=>{e.notification.close();const url=(e.notification.data&&e.notification.data.url)||'./',go=new URL(url,self.registration.scope).hash.slice(1);
 e.waitUntil(self.clients.matchAll({type:'window',includeUncontrolled:true}).then(cs=>{for(const c of cs)if('focus' in c){if(go)c.postMessage({go});return c.focus()}return self.clients.openWindow(url)}))});
