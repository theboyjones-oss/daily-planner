// Turns an email into a suggested task, or null. Everything runs on the phone.
const Rules=(()=>{
  const pad=n=>String(n).padStart(2,'0'),key=d=>d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate());
  const add=(k,n)=>{const[a,b,c]=k.split('-').map(Number);return key(new Date(a,b-1,c+n))};
  const MON='jan feb mar apr may jun jul aug sep oct nov dec'.split(' ');
  const M='(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)';
  const ADVERT=/\d+ ?% ?off|\bsale\b|\bdeals?\b|save (up to|£|\d)|£\d+ off|last chance|shop now|black friday|\bwin\b|giveaway|voucher|newsletter|discount|free delivery|\boffers?\b|upgrade your|gift ideas|\bcredit expires|mentioned you|you missed/i;
  const OVER=/has been delivered|\bdelivered\b(?!.*(today|tomorrow|by|on) )|\breceipt\b|payment (received|confirm\w*|successful)|thank(s| you) for your (payment|order|purchase)|how did|review|feedback|\brun failed\b|refund|cancell?ed|verification code|security alert|password/i;
  const KINDS=[
    ['Travel',/e-?ticket|itinerary|boarding pass|\bflights?\b|check-?in (is )?(now )?open|departure/i,1,1],
    ['Appointment',/appointment|consultation|\binterview\b|check-?up/i,1,1],
    ['Booking',/(booking|reservation)( is| has been)?.{0,20}confirm|confirm\w*.{0,30}(booking|reservation)|your (booking|reservation|stay|visit|tickets?)\b/i,1,1],
    ['Delivery',/out for delivery|arriving|(due|will|going) to be delivered|will be delivered|we'll deliver|delivery (is )?(booked|scheduled|today|tomorrow|date|slot)|ready (to collect|for collection)|available for pickup/i,1,0],
    ['Payment',/invoice|payment (is )?due|payment reminder|\bbill\b|overdue|instalment|direct debit|final reminder|amount due/i,0,0],
    ['Renewal',/renew(s|al|ing)?\b|expir(e|es|ing|y)\b|\bmot\b|will be deleted/i,0,0],
    ['To do',/action (required|needed)|please (complete|sign|return|respond|confirm)|\bdeadline\b|\brsvp\b|\breminder\b|parents'? evening/i,0,0]];
  function dates(t,base){
    const out=[],y0=+base.slice(0,4),put=(i,len,y,m,d)=>{
      const full=y!=null;if(!full)y=y0;let x=new Date(y,m,d);if(x.getMonth()!=m)return;
      if(!full&&key(x)<add(base,-30))x=new Date(y+1,m,d);out.push({i,end:i+len,k:key(x)})};
    const each=(re,f)=>{for(const m of t.matchAll(re))f(m)},mon=s=>MON.indexOf(s.slice(0,3).toLowerCase()),yr=s=>s==null?null:+(s.length==2?'20'+s:s);
    each(new RegExp('\\b(\\d{1,2})(?:st|nd|rd|th)?(?: of)?[ -]'+M+'\\b(?:,?[ -](20\\d\\d))?','gi'),m=>put(m.index,m[0].length,yr(m[3]),mon(m[2]),+m[1]));
    each(new RegExp('\\b'+M+' (\\d{1,2})(?:st|nd|rd|th)?\\b(?!:)(?:,? (20\\d\\d))?','gi'),m=>put(m.index,m[0].length,yr(m[3]),mon(m[1]),+m[2]));
    each(/\b(\d{1,2})[/.](\d{1,2})[/.](20\d\d|\d\d)\b/g,m=>put(m.index,m[0].length,yr(m[3]),m[2]-1,+m[1]));
    each(/\b(20\d\d)-(\d\d)-(\d\d)\b/g,m=>put(m.index,m[0].length,+m[1],m[2]-1,+m[3]));
    each(/\b(today|tomorrow)\b/gi,m=>out.push({i:m.index,end:m.index+m[0].length,k:add(base,/tom/i.test(m[0])?1:0)}));
    each(/\bin (\d{1,2}) days\b/gi,m=>out.push({i:m.index,end:m.index+m[0].length,k:add(base,+m[1])}));
    return out.sort((a,b)=>a.i-b.i);
  }
  function time(t){
    const m=t.match(/\b(?:([01]?\d|2[0-3]):([0-5]\d)(?!\d)\s*(am|pm)?|(1[0-2]|[1-9])\s*(am|pm)\b)/i);if(!m)return'';
    let h=+(m[1]??m[4]);const p=(m[3]||m[5]||'').toLowerCase();if(p)h=h%12+(p=='pm'?12:0);return pad(h)+':'+(m[2]||'00');
  }
  function suggest(m,today){
    const subj=(m.subject||'').replace(/^\s*((re|fwd?|fw)\s*:\s*)+/i,'').replace(/[\p{Extended_Pictographic}\uFE0F]/gu,'').replace(/\s+/g,' ').trim();
    if(!subj||ADVERT.test(subj)||OVER.test(subj))return null;
    const base=m.date?key(new Date(m.date)):today,text=(m.text||'').slice(0,6000);
    let kind=KINDS.find(k=>k[1].test(subj)),near=-1;
    if(!kind){ // the subject says nothing useful: only a real appointment or booking in the opening lines counts
      const top=text.slice(0,700);kind=KINDS.slice(1,3).find(k=>k[1].test(top));
      if(!kind||/unsubscribe/i.test(text)&&ADVERT.test(top))return null;near=top.search(kind[1]);
    }
    const ok=d=>d.k>=today&&d.k<=add(today,400);
    const inSubj=dates(subj,base).filter(ok)[0],inText=dates(text,base).filter(ok);
    let hit=inSubj,src=subj;
    if(!hit&&inText.length){
      src=text;
      if(kind[0]=='Travel')hit=inText.reduce((a,b)=>b.k<a.k?b:a);
      else{const at=near>=0?near:Math.max(0,text.search(kind[1]));hit=inText.reduce((a,b)=>Math.abs(b.i-at)<Math.abs(a.i-at)?b:a)}
    }
    if(!hit){
      if(dates(subj,base).length)return null; // it was about a day that has passed
      if(kind[2]||add(base,14)<today)return null;
    }
    let tm='';
    if(hit&&(kind[3]||kind[0]=='Delivery')){tm=time(src.slice(hit.end,hit.end+60).split('\n').slice(0,2).join(' '))||time(src.slice(Math.max(0,hit.i-30),hit.i));if(!tm&&src==subj)tm=time(subj)}
    return{mail:m.id,key:hit?[kind[0],hit.k,(m.from||'').toLowerCase()].join('|'):'',kind:kind[0],title:subj.length>90?subj.slice(0,88).trim()+'…':subj,date:hit?hit.k:today,time:tm,dated:!!hit,
      note:'From '+(m.from||'an email')+(m.date?', '+new Date(m.date).toLocaleDateString('en-GB',{day:'numeric',month:'short'}):'')};
  }
  return{suggest};
})();
if(typeof module!='undefined')module.exports=Rules;
