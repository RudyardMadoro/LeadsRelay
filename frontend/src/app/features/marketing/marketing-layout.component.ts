import { MarketingMetadata } from './metadata';
import { ActivatedRoute } from '@angular/router';
import { Component, DestroyRef, ElementRef, HostListener, ViewEncapsulation, inject, signal, viewChild } from '@angular/core';
import { Router, RouterLink, RouterLinkActive, RouterOutlet, NavigationEnd } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { BrandComponent } from '../../shared/components/ui';
import { SessionService } from '../../core/authentication/session.service';
import { channels, features, industries } from './product';
import { VisitorService } from './visitor.service';

@Component({
  selector:'app-marketing-layout',imports:[BrandComponent,RouterLink,RouterOutlet,RouterLinkActive],
  templateUrl:'./marketing-layout.component.html',styleUrl:'./marketing-layout.component.scss',
  providers:[MarketingMetadata],encapsulation:ViewEncapsulation.None,host:{class:'lr-site','data-bs-theme':'light'}
})
export class MarketingLayoutComponent {
  readonly session=inject(SessionService);
  readonly visitor=inject(VisitorService);
  readonly menu=signal('');
  readonly section=signal('');
  readonly drawer=viewChild<ElementRef<HTMLDialogElement>>('drawer');
  readonly year=new Date().getFullYear();
  readonly product=features.map(f=>[f.slug==='reporting'?'Reporting and Analytics':f.name,'/features/'+f.slug]);
  readonly solutions=industries.map(i=>[i.name,'/solutions/'+i.slug]);
  readonly integrations=channels.map((c,i)=>[c.name,(this.session.me()&&i<3?'/channels/':'/integrations/')+c.slug]);
  readonly resources=[['FAQs','/faq'],['Getting Started','/register'],['Product Overview','/product'],['Support','/contact']];
  readonly nav=[
    {name:'Product',url:'/product',links:this.product},{name:'Solutions',url:'/solutions',links:this.solutions},
    {name:'Integrations',url:'/integrations',links:this.integrations},{name:'Pricing',url:'/pricing',links:[]},
    {name:'Resources',url:'/faq',links:this.resources},{name:'Contact Sales',url:'/contact',links:[]}
  ];
  readonly groups=[
    {name:'Product',links:[['Features','/product'],['Pricing','/pricing'],this.product[0],['Integrations','/integrations'],this.product[5]]},
    {name:'Solutions',links:this.solutions},{name:'Resources',links:[...this.resources,['Book a Demo','/book-demo']]},
    {name:'Company',links:[['About','/about'],['Contact Sales','/contact'],['Privacy Policy','/privacy'],['Terms of Service','/terms'],['Cookie Policy','/cookies']]}
  ];
  private trigger?:HTMLButtonElement;
  constructor(){
    const route=inject(ActivatedRoute), metadata=inject(MarketingMetadata);
    inject(DestroyRef).onDestroy(()=>metadata.clear());
    inject(Router).events.pipe(takeUntilDestroyed()).subscribe(event=>{
      if(event instanceof NavigationEnd) {
        const path=event.urlAfterRedirects.split(/[?#]/)[0];
        this.section.set(path.startsWith('/features/')?'/product':path.startsWith('/channels/')?'/integrations':'/'+path.split('/')[1]);
        this.menu.set('');
        this.drawer()?.nativeElement.close();
        const page=route.snapshot.firstChild;
        if(page){
          metadata.apply(page);
          if(page.data['title'])this.visitor.visit(event.urlAfterRedirects);
        }
      }
    });
  }
  toggle(name:string,trigger:HTMLButtonElement) {
    this.trigger=trigger;
    this.menu.update(current=>current===name?'':name);
  }
  @HostListener('document:keydown.escape') escape(){
    if(this.menu()){this.menu.set('');this.trigger?.focus();}
  }
  @HostListener('document:click',['$event.target'])
  @HostListener('document:focusin',['$event.target'])
  outside(target:EventTarget|null) {
    if(target instanceof Element && !target.closest('.lr-menu')) this.menu.set('');
  }
}
