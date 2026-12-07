(function(){
  const listeners=[];
  const pending=new Map();let nextId=1;
  const nativeBridge=window.MangaNative;
  const bridge={
    send:function(cmd,payload){return new Promise(function(resolve,reject){
      if(!nativeBridge||typeof nativeBridge.postMessage!=="function"){
        reject(new Error("Android download bridge is unavailable. Update Android System WebView."));
        return;
      }
      const id=String(nextId++);
      const timer=setTimeout(function(){
        const task=pending.get(id);
        if(!task)return;
        pending.delete(id);
        task.reject(new Error("Android bridge timed out"));
      },60000);
      pending.set(id,{resolve:resolve,reject:reject,timer:timer});
      try {
        nativeBridge.postMessage(JSON.stringify(Object.assign({id:id,cmd:cmd},payload||{})));
      } catch(error) {
        clearTimeout(timer);
        pending.delete(id);
        reject(error);
      }
    });},
    receive:function(raw){let msg;try{msg=JSON.parse(raw);}catch(e){return;}
      const task=pending.get(String(msg.id));if(!task)return;pending.delete(String(msg.id));
      clearTimeout(task.timer);
      if(msg.ok)task.resolve(msg.value);else task.reject(new Error(msg.error||"Native request failed"));
    }
  };
  // WebMessageListener replies arrive as message events on its injected object.
  if(nativeBridge) nativeBridge.onmessage=function(event){bridge.receive(event.data);};
  window.MangaNativeBridge=bridge;
  const storage={get:function(d){return Promise.resolve(Object.assign({},d||{}));},set:function(){return Promise.resolve();},remove:function(){return Promise.resolve();},onChanged:{addListener:function(fn){listeners.push(fn);}}};
  const runtime={sendMessage:function(m){
    if(m.cmd==="fetchText"||m.cmd==="fetchImage")return bridge.send(m.cmd,{url:m.url,referrer:m.referrer||""}).then(v=>[true,v],e=>[false,String(e)]);
    if(m.cmd==="identify")return Promise.resolve("chrome");
    if(m.cmd==="openOptions")return Promise.resolve();
    return Promise.resolve([false,"Unsupported Android bridge command: "+m.cmd]);
  }};
  window.chrome={runtime:runtime,storage:{local:storage}};window.browser=window.chrome;
})();