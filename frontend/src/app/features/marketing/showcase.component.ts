import { Component, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { features } from './product';
import { PreviewComponent } from './preview.component';

@Component({
  selector:'app-showcase',imports:[RouterLink,PreviewComponent],
  template:`
    <section class="block wrap" id="showcase" tabindex="-1">
      <h2 class="center">Everything your sales team needs to close more deals.</h2>
      <div role="tablist" tabindex="-1" aria-label="Product features" (keydown)="move($event)">
        @for(item of features;track item.slug;let i=$index){
          <button type="button" role="tab" [id]="item.slug" aria-controls="show-panel"
            [attr.aria-selected]="index()===i" [tabIndex]="index()===i?0:-1" (click)="index.set(i)">{{item.name}}</button>
        }
      </div>
      <div role="tabpanel" tabindex="0" id="show-panel" [attr.aria-labelledby]="features[index()].slug">
        @for(item of [features[index()]];track item.slug){
          <div class="split">
            <div><h3>{{item.title}}</h3><p>{{item.text}}</p>
              <ul class="checks">@for(p of item.points;track p){<li><i aria-hidden="true" class="ti ti-check"></i>{{p}}</li>}</ul>
              <a class="text-link" [routerLink]="'/features/'+item.slug">Learn More <i aria-hidden="true" class="ti ti-arrow-right"></i></a>
            </div>
            <app-product-preview avatarId="showcase-face" [feature]="item.slug"/>
          </div>
        }
      </div>
    </section>`,
  styles:[`
    section {scroll-margin-top:68px}
    [role=tablist] {display:flex;justify-content:center;flex-wrap:wrap;gap:6px;margin:32px 0 46px}
    button {padding:12px 18px;border-radius:9px;font-weight:600}
    button[aria-selected=true] {background:#1165d6;color:white}
    .split {animation:lr-enter .32s both}
    .split h3 {font-size:clamp(26px,2.5vw,36px);margin-bottom:20px}
    @media(max-width:600px){[role=tablist]{display:grid;grid-template-columns:1fr 1fr;margin:22px 0}button{font-size:14px;padding:9px 4px;min-height:44px}}
  `]
})
export class ShowcaseComponent {
  readonly features=features;
  readonly index=signal(0);
  move(event:KeyboardEvent){
    const n=features.length;
    const keys:Record<string,number>={ArrowLeft:(this.index()+n-1)%n,ArrowRight:(this.index()+1)%n,Home:0,End:n-1};
    if(Object.hasOwn(keys,event.key)){
      event.preventDefault();
      this.index.set(keys[event.key]);
      (event.currentTarget as HTMLElement).querySelectorAll('button')[this.index()].focus();
    }
  }
}
