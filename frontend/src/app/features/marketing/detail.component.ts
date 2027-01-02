import { Component, inject } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { features, industries, channels } from './product';
import { ChannelIconComponent } from './channel-icon.component';
import { PreviewComponent } from './preview.component';
import { ShowcaseComponent } from './showcase.component';
import { FaqComponent } from './faq.component';
import { policies } from './policies';

@Component({
  selector:'app-marketing-detail',imports:[RouterLink,ChannelIconComponent,PreviewComponent,ShowcaseComponent,FaqComponent],
  templateUrl:'./detail.component.html', styles:[`
    .steps {background:var(--pale);border-radius:18px;padding:clamp(22px,3vw,44px)}
    .steps li {padding:12px 4px;border-bottom:1px solid #d2e0f8;font-weight:600}
    .steps p {margin:24px 0 0}
    .tile app-channel-icon {font-size:42px;margin:0 0 22px}
    .prose {max-width:760px}
    .prose h2,.steps h2 {font-size:27px}
    .prose h2 {margin-top:32px}
    .prose p {font-size:18px}
  `]
})
export class DetailComponent {
  readonly path=inject(ActivatedRoute).snapshot.routeConfig?.path??'';
  readonly slug=this.path.split('/')[1];
  readonly industries=industries;
  readonly channels=channels;
  readonly signedIn=!!inject(SessionService).me();
  readonly feature=features.find(f=>f.slug===this.slug);
  readonly industry=industries.find(i=>i.slug===this.slug);
  readonly channel=channels.find(c=>c.slug===this.slug);
  readonly policy=policies[this.path];
}
