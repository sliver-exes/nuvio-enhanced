package com.nuvio.app.features.fork

import com.nuvio.app.features.browser.AdBlockList
import com.nuvio.app.features.browser.isSameSite
import com.nuvio.app.features.webresolver.hasArchiveFileName
import com.nuvio.app.features.webresolver.hasMediaFileName
import com.nuvio.app.features.webresolver.isAllowedWebUrl
import com.nuvio.app.features.webresolver.urlHost

/** What the browser does with a new window a page asks for. */
internal enum class PopupAction {
    /** Nothing opens: an ad host, a non-web scheme or an empty address. */
    Drop,

    /** A link of the same site: loads in the page view (there is no second web view). */
    LoadHere,

    /** The address is a file (video, archive): handed to the file finder, which opens its dialog. */
    FileCandidate,

    /** Another site: never shown as a page; the address only joins the file finder's candidates. */
    Candidate,
}

/**
 * The one rule for a popup, new window or target=_blank on both platforms. A tap anywhere on a page counts as a
 * user gesture (an ad overlay included), so "a gesture opened it" is not enough: another site is never loaded.
 * Set lookups only (see [AdBlockList.shouldBlock]); no regex.
 */
internal fun popupAction(
    target: String?,
    pageUrl: String?,
    typedUrl: String?,
    adBlock: AdBlockList?,
    acceptArchives: Boolean = true,
): PopupAction {
    val url = target?.trim().orEmpty()
    if (url.isEmpty() || !isAllowedWebUrl(url)) return PopupAction.Drop
    val host = urlHost(url) ?: return PopupAction.Drop
    if (adBlock?.shouldBlock(url, typedUrl) == true) return PopupAction.Drop
    if (hasMediaFileName(url) || (acceptArchives && hasArchiveFileName(url))) return PopupAction.FileCandidate
    val pageHost = urlHost(pageUrl)
    if (pageHost != null && isSameSite(host, pageHost)) return PopupAction.LoadHere
    return PopupAction.Candidate
}

internal object ForkBrowserScripts {
    /**
     * Injected into every page of the browser (document start, again at load; idempotent). Hides ad slots by selector
     * and in-page-push overlays by what they are: a fixed box, wide and tall enough to be a card, with a link or frame
     * to another site, that is either labelled "Ad", named like a push widget, or added after the page had loaded.
     * A box whose links look like what the person came for (download, mirror, play...) is never hidden; neither is a box
     * with a form field or a captcha / challenge frame (hcaptcha, recaptcha, Cloudflare Turnstile), and a late box that
     * only holds a cross-site frame is not enough (links or a close control are).
     * A link the person taps with target=_blank (a hoster or mirror page) is turned into a same-window link, so it
     * opens in the page view as in 4.4.0; its address still goes through the ad rules. A link inside a fixed overlay
     * that points to another site and does not look wanted is left alone (it stays a blocked popup).
     * The same text is run in a real browser by scripts/browser-sim/cosmetic-check.py (fake page with overlays).
     */
    const val COSMETIC_SCRIPT: String =
        "(function(){if(window.__nvCos)return;window.__nvCos=1;" +
            "var H=location.hostname.toLowerCase(),ready=false;" +
            "function site(h){h=(h||'').toLowerCase();return h===H||h.slice(-(H.length+1))==='.'+H||H.slice(-(h.length+1))==='.'+h;}" +
            "function host(u){try{return new URL(u,location.href).hostname}catch(e){return ''}}" +
            "var CSS='ins.adsbygoogle,iframe[src*=\"doubleclick.net\"],iframe[src*=\"googlesyndication\"],[id^=\"google_ads_\"],[id^=\"div-gpt-ad\"],[class~=\"adsbygoogle\"]{display:none!important}';" +
            "function addStyle(){var r=document.head||document.documentElement;if(!r)return;var s=document.createElement('style');s.textContent=CSS;r.appendChild(s);}" +
            "var LABEL=/^(ad|ads|advert|advertisement|sponsored|promoted)\$/i;" +
            "var WANTED=/download|mirror|server|watch|play|stream|episode|season|subtitle|tbox|resume|extract/i;" +
            "var PUSHY=/in-?page|push|notif|onesignal|pushengage|subscribe|popunder|interstitial|floating-?ad|sticky-?ad/i;" +
            "var CLOSE=/^(x|\\u00d7|\\u2715|\\u2716|close)\$/i;" +
            "var CHALLENGE=/hcaptcha\\.com|recaptcha|challenges\\.cloudflare\\.com|turnstile|arkoselabs|funcaptcha|geetest/i;" +
            "var CAPT=/captcha|turnstile|cf-chl|challenge/i;" +
            "function fixedBox(e){var s=getComputedStyle(e);if(s.position!=='fixed'&&s.position!=='sticky')return false;if(s.display==='none'||s.visibility==='hidden')return false;" +
            "var r=e.getBoundingClientRect();return r.width>=Math.min(240,innerWidth*0.5)&&r.height>=48&&r.height<=innerHeight*0.7;}" +
            "function roots(e){return e.shadowRoot?[e,e.shadowRoot]:[e];}" +
            "function scan(e){var n=0,nl=0,wanted=false,label=false,close=false,safe=false;roots(e).forEach(function(r){" +
            "if(r.querySelector('input:not([type=hidden]),textarea,select'))safe=true;" +
            "r.querySelectorAll('a[href],iframe[src]').forEach(function(a){var u=a.href||a.src||'';if(u.indexOf('http')!==0)return;if(CHALLENGE.test(u))safe=true;if(!site(host(u))){n++;if(a.tagName!=='IFRAME')nl++;}if(WANTED.test((a.textContent||'')+' '+u))wanted=true;});" +
            "r.querySelectorAll('span,div,small,p,b,i,label,button,a').forEach(function(x){if(x.children.length>0)return;var t=(x.textContent||'').trim();if(LABEL.test(t))label=true;if(CLOSE.test(t)||/close|dismiss/i.test(x.getAttribute('aria-label')||''))close=true;});});" +
            "return{n:n,nl:nl,wanted:wanted,label:label,close:close,safe:safe};}" +
            "function isAd(e,late){if(e.nodeType!==1||e.__nvHid)return false;var tag=e.tagName;if(tag==='HEADER'||tag==='NAV'||tag==='VIDEO'||tag==='BODY'||tag==='HTML')return false;" +
            "if(!fixedBox(e))return false;if(CAPT.test(e.id+' '+e.className))return false;var c=scan(e);if(c.safe||(c.wanted&&!c.label))return false;" +
            "if(c.label&&c.n>0)return true;if(PUSHY.test(e.id+' '+e.className)&&(c.n>0||c.close))return true;" +
            "if(late&&!c.wanted&&(c.nl>0||c.close))return true;return false;}" +
            "function hide(e){e.__nvHid=1;e.style.setProperty('display','none','important');}" +
            "function sweep(nodes){nodes.forEach(function(e){if(isAd(e,!!e.__nvLate))hide(e);});}" +
            "function bodyKids(){return document.body?Array.prototype.slice.call(document.body.children):[];}" +
            "var pending=[],timer=0;" +
            "function later(){if(timer)return;timer=setTimeout(function(){timer=0;var l=pending;pending=[];sweep(l.concat(bodyKids()));},350);}" +
            "var watching=false;" +
            "function watch(){if(watching||!document.documentElement)return;watching=true;" +
            "try{new MutationObserver(function(ms){ms.forEach(function(m){m.addedNodes.forEach(function(n){if(n.nodeType!==1)return;if(ready)n.__nvLate=1;pending.push(n);});});later();}).observe(document.documentElement,{childList:true,subtree:true});}catch(x){watching=false;}}" +
            "function start(){watch();addStyle();ready=true;sweep(bodyKids());" +
            "[600,1500,3500,7000,12000].forEach(function(t){setTimeout(function(){sweep(bodyKids());},t);});}" +
            "function tapped(ev){if(!ev.isTrusted)return;var t=ev.composedPath?ev.composedPath()[0]:ev.target;var a=t&&t.closest?t.closest('a[target]'):null;if(!a)return;" +
            "var w=(a.getAttribute('target')||'').toLowerCase();if(w!=='_blank'&&w!=='_new')return;var u=a.href||'';if(u.indexOf('http')!==0)return;" +
            "if(!site(host(u))){for(var p=a;p&&p.nodeType===1;p=p.parentElement){var ps=getComputedStyle(p).position;if(ps==='fixed'||ps==='sticky'){if(!WANTED.test((a.textContent||'')+' '+u))return;break;}}}" +
            "a.setAttribute('target','_self');}" +
            "document.addEventListener('click',tapped,true);" +
            "watch();" +
            "if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',function(){setTimeout(start,0);});}else{start();}" +
            "})()"
}
