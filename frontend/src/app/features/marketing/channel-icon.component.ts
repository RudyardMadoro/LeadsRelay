import { Component, input } from '@angular/core';

@Component({
  selector:'app-channel-icon',
  host:{'aria-hidden':'true'},
  template:`@switch(channel()){
    @case('messenger'){<span class="messenger"><svg viewBox="0 0 32 32"><path fill="white" d="m5 21 8-10q1-1 2 0l5 3 7-5-8 11q-1 1-2 0l-5-4z"/></svg></span>}
    @case('facebook-lead-ads'){<span class="facebook"><svg viewBox="0 0 32 32"><path fill="white" d="M14 32V19h-4v-5h4v-3q0-7 7-7l4 .4v5h-3q-2 0-2 2V14h5l-1 5h-4v13z"/></svg></span>}
    @case('instagram'){<span class="instagram"><i class="ti ti-brand-instagram"></i></span>}
    @default {<span class="whatsapp"><i class="ti ti-brand-whatsapp"></i></span>}
  }`,
  styles:[`
    :host,span,svg {display:inline-grid;place-items:center;width:1em;height:1em;line-height:1;vertical-align:middle}
    .ti {font-size:1.18em;line-height:1;display:block;transform:translate(-7.6%,-7.6%)}
    .whatsapp {color:#08a846}
    .instagram i {background:linear-gradient(210deg,#6f27e9 13%,#e01177 49%,#ff9b18 76%);background-clip:text;color:transparent}
    .messenger {border-radius:50% 50% 50% 12%;background:linear-gradient(30deg,#0785ff 12%,#823aff 55%,#ff5279 92%)}
    .facebook {background:#116af5;border-radius:50%;overflow:hidden}
  `]
})
export class ChannelIconComponent {readonly channel=input.required<string>();}
