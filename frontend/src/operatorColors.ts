/** PentaGo fallback palette by published source, not official operator branding. */
export const sourceColors: Readonly<Record<string,string>> = Object.freeze({tub:'#08734c',cp:'#5940a4',ave:'#205eb0',gmr:'#a33159',fml:'#a45114',bcl:'#4c657e','cav-l1':'#006b83','cav-l2':'#855b19'});
export function routeColor(source?:string, mode?:string, published?:string|null):string {
  const valid=typeof published==='string'?published.trim().replace(/^#/,''):undefined;
  if(valid && /^[0-9a-f]{6}$/i.test(valid))return '#'+valid.toLowerCase();
  return source && Object.hasOwn(sourceColors,source) ? sourceColors[source] : (mode==='RAIL'?'#5940a4':'#08734c');
}
export function contrastInk(hex:string):string {
  const values=[1,3,5].map(i=>parseInt(hex.slice(i,i+2),16)/255).map(v=>v<=0.04045?v/12.92:((v+0.055)/1.055)**2.4);
  return values[0]*.2126+values[1]*.7152+values[2]*.0722>.179?'#111820':'#ffffff';
}
export function badgeColors(source?:string,mode?:string,published?:string|null){const backgroundColor=routeColor(source,mode,published);return {backgroundColor,color:contrastInk(backgroundColor)};}
