// Live, read-only search probes using LX Mobile's current request shapes.
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const root = path.resolve(__dirname, '../..');
const query = process.argv[2] || '晴天 周杰伦';
function sign(text) {
  const bytes = crypto.createHash('sha1').update(text).digest();
  const hash = bytes.toString('hex').toUpperCase();
  const pick = indexes => indexes.map(i => hash[i]).join('');
  const mask = [89,39,179,150,218,82,58,252,177,52,186,123,120,64,242,133,143,161,121,179];
  const encoded = Buffer.from(mask.map((b,i)=>b^bytes[i])).toString('base64').replace(/[/+=]/g,'');
  return ('zzc'+pick([23,14,6,36,16,40,7,19])+encoded+pick([16,1,32,12,19,27,8,5])).toLowerCase();
}
async function probe(platform, url, options) {
  try {
    const response = await fetch(url, {...options, signal:AbortSignal.timeout(15000)});
    const text = await response.text();
    let body;
    try { body = JSON.parse(text); } catch { body = {invalidJson:text.slice(0,100)}; }
    const out = path.join(root,'.work',`probe-search-${platform}.json`);
    fs.mkdirSync(path.dirname(out), {recursive:true});
    fs.writeFileSync(out, JSON.stringify(body,null,2));
    console.log(JSON.stringify({platform,status:response.status,code:body.code ?? body.error_code,keys:Object.keys(body),file:path.relative(root,out)}));
    return response.ok && (body.code === 0 || body.code === '000000' || body.error_code === 0);
  } catch (e) { console.log(JSON.stringify({platform,error:e.message})); return false; }
}
async function main() {
  const module = 'music.search.SearchCgiService';
  const data = JSON.stringify({comm:{ct:'19',cv:'2151',uin:'0',tmeAppID:'qqmusic',tmeLoginType:0},[module]:{module,method:'DoSearchForQQMusicDesktop',param:{grp:1,num_per_page:10,page_num:1,query,remoteplace:'txt.newclient.top',search_type:0,searchid:crypto.randomBytes(16).toString('hex').toUpperCase()+'00000'}}});
  const time = String(Date.now());
  const deviceId = '963B7AA0D21511ED807EE5846EC87D20';
  const mgSign = crypto.createHash('md5').update(`${query}6cdc72a439cef99a3418d2a78aa28c73yyapp2d16148780a1dcc7408e06336b98cfd50${deviceId}${time}`).digest('hex');
  const results = await Promise.all([
    probe('tx', `https://u.y.qq.com/cgi-bin/musics.fcg?sign=${sign(data)}`,{method:'POST',headers:{'User-Agent':'QQMusic 14090508(android 12)','Content-Type':'application/json'},body:data}),
    probe('kg', `https://songsearch.kugou.com/song_search_v2?keyword=${encodeURIComponent(query)}&page=1&pagesize=10&userid=0&clientver=&platform=WebFilter&filter=2&iscorrection=1&privilege_filter=0&area_code=1`),
    probe('mg', `https://jadeite.migu.cn/music_search/v3/search/searchAll?isCopyright=1&isCorrect=0&pageNo=1&pageSize=10&searchSwitch=${encodeURIComponent(JSON.stringify({song:1,album:0,singer:0,tagSong:0,mvSong:0,songlist:0,bestShow:1}))}&sort=0&sid=USS&text=${encodeURIComponent(query)}`,{headers:{uiVersion:'A_music_3.6.1',deviceId,timestamp:time,sign:mgSign,channel:'0146921'}})
  ]);
  if (results.some(ok => !ok)) process.exitCode = 1;
  console.log('zzcSign vector {} =', sign('{}'));
}
main().catch(e=>{console.error(e);process.exitCode=1;});
