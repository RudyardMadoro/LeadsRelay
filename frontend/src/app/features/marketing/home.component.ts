import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { channels,industries } from './product';
import { PreviewComponent } from './preview.component';
import { ChannelIconComponent } from './channel-icon.component';
import { ShowcaseComponent } from './showcase.component';

@Component({
  selector:'app-marketing-home', imports:[RouterLink,PreviewComponent,ChannelIconComponent,ShowcaseComponent],
  templateUrl:'./home.component.html',styleUrl:'./home.component.scss'
})
export class HomeComponent {
  readonly channels=channels;
  readonly industries=industries;
  readonly problems=[
    ['messages','Scattered conversations','Bring customer enquiries into one shared inbox.'],
    ['calendar-event','Missed follow-ups','Create tasks, reminders and clear next actions.'],
    ['history','Lost conversation history','Give authorised teammates the context to continue a conversation.'],
    ['activity','Limited performance visibility','Monitor response times, conversions and sales team performance.']
  ];
  readonly steps=[
    ['affiliate','Connect your channels.','Link your business accounts and map lead forms.'],
    ['inbox','Capture your leads.','Keep enquiries with contact details and source history.'],
    ['users','Assign and collaborate.','Choose an owner, leave notes and share follow-ups.'],
    ['trophy','Convert and measure.','Record the outcome and compare results by channel.']
  ];
  demonstrate(){
    const demo=document.getElementById('showcase');
    demo?.focus({preventScroll:true});
    demo?.scrollIntoView({behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'});
  }
}
