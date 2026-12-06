(function(){
  const listeners=[];
  const storage={
    get:function(defaults){return Promise.resolve(Object.assign({},defaults||{}));},
    set:function(){return Promise.resolve();},
    remove:function(){return Promise.resolve();},
    onChanged:{addListener:function(fn){listeners.push(fn);}}
  };
  const runtime={
    sendMessage:function(message){
      try {
        if(message.cmd==="fetchText") return Promise.resolve([true,MangaNative.fetchText(message.url,message.referrer||"")]);
        if(message.cmd==="fetchImage") return Promise.resolve([true,MangaNative.fetchImage(message.url,message.referrer||"")]);
        if(message.cmd==="identify") return Promise.resolve("chrome");
        if(message.cmd==="openOptions") return Promise.resolve();
        return Promise.resolve([false,"Unsupported Android bridge command: "+message.cmd]);
      } catch(e) { return Promise.resolve([false,String(e)]); }
    }
  };
  window.chrome={runtime:runtime,storage:{local:storage}};
  window.browser=window.chrome;
})();