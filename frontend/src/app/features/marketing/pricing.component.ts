import { Component, inject, signal } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { label } from '../../shared/components/ui';
import { FaqComponent } from './faq.component';
import { VisitorService } from './visitor.service';

export interface Offer {
  code:string;version:number;name:string;description:string;featured:boolean;quoteOnly:boolean;
  limits:Record<string,number>;features:string[];
  prices:Record<string,{annual:number|null;monthly:number|null;saving:number|null}>;
}
export interface Catalogue {currencies:string[];plans:Offer[];trialDays:number;trialName?:string}

@Component({
  selector:'app-public-pricing',imports:[DecimalPipe,RouterLink,FaqComponent],
  templateUrl:'./pricing.component.html',styleUrl:'./pricing.component.scss'
})
export class PricingComponent {
  private readonly http=inject(HttpClient);
  readonly visitor=inject(VisitorService);
  readonly data=signal<Catalogue|null>(null);
  readonly error=signal(false);
  readonly cycle=signal<'monthly'|'annual'>('monthly');
  readonly currency=signal('');
  readonly label=(key:string)=>label(key).replace(/\bCsv\b/gi,'CSV').replace(/\bWhatsapp\b/gi,'WhatsApp');
  readonly limits=[['USERS','Users','user'],['LEADS','Leads per month','lead per month'],['CHANNELS','Channel assets','channel asset'],['PIPELINES','Pipelines'],['RULES','Routing rules']];
  constructor(){this.load();}
  load(){
    this.error.set(false);
    this.http.get<Catalogue>('/api/public/pricing').subscribe({
      next:catalogue=>{this.currency.set(catalogue.currencies[0]);this.data.set(catalogue);},
      error:()=>this.error.set(true)
    });
  }
  limitAccess(p:Offer,key:string){
    if(key==='RULES' && !p.features.includes('AUTOMATIC_ROUTING'))return 'Not included';
    if(key==='PIPELINES' && !p.features.includes('CUSTOM_PIPELINES'))return 'Default only';
    return null;
  }
  get features(){return Array.from(new Set(this.data()?.plans.flatMap(p=>p.features)));}
  selection(p:Offer){return {code:p.code,version:p.version,cycle:this.cycle().toUpperCase(),currency:this.currency()};}
}
