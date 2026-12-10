package br.com.emvlog.app

import android.webkit.WebView

/**
 * v203 · TELA NÃO ESCORREGA PARA O LADO (Coletas Omni e outras).
 * Algumas telas ficavam mais largas que o celular (abas em linha, nome de arquivo PDF sem espaço,
 * grade de campos com input de largura mínima) e a página inteira se mexia para a lateral.
 * Aqui o app trava a largura da página na tela, deixa os campos encolherem, quebra textos longos
 * e transforma em rolagem própria só a faixa (ex.: as abas) que não cabe.
 */
object AjusteTela {
    private const val JS = """(function(){
if(window.__emvAjusteTela)return;window.__emvAjusteTela=1;
var css='html,body{max-width:100%!important;overflow-x:clip!important;overscroll-behavior-x:none}'+
'body{overflow-wrap:anywhere}'+
'input,select,textarea{min-width:0!important;max-width:100%!important;box-sizing:border-box}'+
'img,video,canvas,svg{max-width:100%}'+
'.emv-faixa-rola{overflow-x:auto!important;overflow-y:hidden;-webkit-overflow-scrolling:touch;scrollbar-width:none;touch-action:pan-x pan-y}'+
'.emv-faixa-rola::-webkit-scrollbar{display:none}'+
'.emv-faixa-rola>*{flex-shrink:0}'+
'.emv-grade>*{min-width:0!important}'+
'.emv-grade input:not([type=checkbox]):not([type=radio]):not([type=range]),.emv-grade select,.emv-grade textarea{width:100%!important}';
var st=document.createElement('style');st.id='emv-ajuste-tela';st.textContent=css;
(document.head||document.documentElement).appendChild(st);
function faixas(){
  var el=document.body?document.body.getElementsByTagName('*'):[];
  for(var i=0;i<el.length;i++){
    var e=el[i];
    if(e.scrollWidth<=e.clientWidth+2||e.classList.contains('emv-faixa-rola')||e.classList.contains('emv-grade'))continue;
    var c=getComputedStyle(e);
    if(c.display==='grid'||c.display==='inline-grid'){e.classList.add('emv-grade');continue;}
    if(e.clientHeight>140)continue;
    if((c.display==='flex'||c.display==='inline-flex')&&c.flexDirection.indexOf('row')===0&&c.flexWrap==='nowrap'&&c.overflowX==='visible')e.classList.add('emv-faixa-rola');
  }
}
var t=0;function agenda(){if(t)return;t=setTimeout(function(){t=0;faixas();},250);}
faixas();
new MutationObserver(agenda).observe(document.documentElement,{childList:true,subtree:true});
window.addEventListener('resize',agenda);
})();"""

    fun aplicar(web: WebView) {
        try { web.evaluateJavascript(JS, null) } catch (_: Exception) {}
    }
}
