// Static public metadata shells. No API access, sessions, prices or runtime secrets.
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { publicPages } from '../src/app/features/marketing/product.ts';

const out='dist/leadsrelay-frontend/browser';
const origin=new URL(process.env.PUBLIC_WEBSITE_URL || 'http://localhost:4200');
if(origin.href!==origin.origin+'/' || (origin.protocol!=='https:' && origin.hostname!=='localhost'))
  throw Error('PUBLIC_WEBSITE_URL must be a bare HTTPS origin or local development URL.');
const base=origin.origin;
const html=readFileSync(join(out,'index.html'),'utf8');
const escape=value=>value.replaceAll('&','&amp;').replaceAll('"','&quot;').replaceAll('<','&lt;');
const sitemap=[];
writeFileSync(join(out,'app.html'),html.replace('</head>','<meta name="robots" content="noindex" data-public></head>'));
for(const {path,title,description} of publicPages){
  const url=base+'/'+path;
  const draft=['privacy','terms','cookies'].includes(path);
  if(!draft)sitemap.push('<url><loc>'+url+'</loc></url>');
  const tags=[
    '<title>'+escape(title)+'</title>',
    '<link data-public rel="canonical" href="'+url+'">',
    '<meta data-public name="description" content="'+escape(description)+'">',
    ...Object.entries({'og:title':title,'og:description':description,'og:url':url,'og:type':'website','og:image':base+'/mark.svg',
      'twitter:card':'summary','twitter:title':title,'twitter:description':description})
      .map(([k,v])=>'<meta data-public '+(k.startsWith('og:')?'property':'name')+'="'+k+'" content="'+escape(v)+'">'),
    draft?'<meta data-public name="robots" content="noindex">':'',
    '<script data-public type="application/ld+json">'+JSON.stringify({'@context':'https://schema.org','@type':'SoftwareApplication',
      name:'LeadsRelay',applicationCategory:'BusinessApplication',operatingSystem:'Web',url:base+'/'})+'</script>'
  ];
  const dir=join(out,path);
  mkdirSync(dir,{recursive:true});
  writeFileSync(join(dir,'index.html'),html.replace(/<title>.*?<\/title>/,tags.join('\n')));
}
writeFileSync(join(out,'sitemap.xml'),'<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'+sitemap.join('\n')+'\n</urlset>\n');
writeFileSync(join(out,'robots.txt'),'User-agent: *\nDisallow: /api/\nDisallow: /platform\nDisallow: /billing\nDisallow: /verify\nDisallow: /join\nSitemap: '+base+'/sitemap.xml\n');
