import { DOCUMENT, Injectable, inject } from '@angular/core';
import { ActivatedRouteSnapshot } from '@angular/router';

@Injectable()
export class MarketingMetadata {
  private readonly doc=inject(DOCUMENT);
  clear(){
    this.doc.head.querySelectorAll('[data-public]').forEach(n=>n.remove());
  }
  apply(route:ActivatedRouteSnapshot){
    this.clear();
    const {title,description,path}=route.data;
    const meta=(name:string,content:string)=>{
      const tag=this.doc.createElement('meta');
      tag.setAttribute(name.startsWith('og:')?'property':'name',name);
      tag.setAttribute('data-public','');
      tag.content=content;
      this.doc.head.appendChild(tag);
    };
    if(!title){meta('robots','noindex');return;}
    const origin=this.doc.location.origin;
    const url=origin+'/'+path;
    const canonical=this.doc.createElement('link');
    canonical.setAttribute('data-public','');canonical.rel='canonical';canonical.href=url;
    this.doc.head.appendChild(canonical);
    meta('description',description);meta('og:title',title);meta('og:description',description);
    meta('og:url',url);meta('og:type','website');meta('og:image',origin+'/mark.svg');
    meta('twitter:card','summary');meta('twitter:title',title);meta('twitter:description',description);
    if(['privacy','terms','cookies'].includes(path))meta('robots','noindex');
    const script=this.doc.createElement('script');
    script.type='application/ld+json';script.setAttribute('data-public','');
    script.textContent=JSON.stringify({'@context':'https://schema.org','@type':'SoftwareApplication',
      name:'LeadsRelay',applicationCategory:'BusinessApplication',operatingSystem:'Web',url:origin+'/'});
    this.doc.head.appendChild(script);
  }
}
