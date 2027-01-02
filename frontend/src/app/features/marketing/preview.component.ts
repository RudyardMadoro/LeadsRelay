import { Component, input, signal } from '@angular/core';
import { ChannelIconComponent } from './channel-icon.component';

@Component({
  selector:'app-product-preview', imports:[ChannelIconComponent],
  templateUrl:'./preview.component.html',styleUrl:'./preview.component.scss'
})
export class PreviewComponent {
  readonly feature=input('shared-inbox');
  readonly avatarId=input('inbox-face');
  readonly selected=signal(0);
  readonly threads=[
    {name:'Lerato M.',channel:'whatsapp',label:'WhatsApp',time:'10:24',message:'Can I book a viewing for Saturday?',reply:'Would 10 am work for you?',owner:'Thabo',note:'Confirm the time with the owner.',task:'Viewing · Sat 10 am'},
    {name:'Sipho D.',channel:'messenger',label:'Messenger',time:'09:47',message:'Do you have 2-bedroom units available?',reply:'Yes, near the park. Shall I send details?',owner:'Amina',note:'Prefers a ground floor unit.',task:'Call · Fri 2 pm'},
    {name:'Naledi K.',channel:'instagram',label:'Instagram',time:'Yesterday',message:'What’s the rent for this property?',reply:'Which listing caught your eye?',owner:'Kai',note:'Send the rental brochure.',task:'Follow up · Fri 4 pm'}
  ];
}
