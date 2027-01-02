import { Component, input } from '@angular/core';

export const faqs=[
  ['What is LeadsRelay?','A shared workspace for capturing leads, assigning owners, managing conversations and tracking follow-ups.'],
  ['Which channels can I connect?','WhatsApp Business, Facebook Messenger and Instagram professional messaging support conversations. Facebook Lead Ads captures Instant Form submissions. Account permissions, provider approval and plan access apply.'],
  ['Can several people work on one lead?','Yes. On plans with collaboration, one primary owner can work with additional representatives. Access follows workspace permissions.'],
  ['Can I connect my existing WhatsApp Business account?','An administrator can configure an eligible WhatsApp Cloud API business number. Check number eligibility and permissions before planning a migration.'],
  ['Can I customise my pipeline?','With custom pipelines you can configure stages, transitions and required answers, and choose a default pipeline per service.'],
  ['Can I automatically assign leads?','With automatic routing enabled, administrators can define assignment rules, check service eligibility and preview routing decisions.'],
  ['What if a representative leaves?','Review open leads and tasks, transfer work and suspend the membership. Do not assume suspension reassigns existing work.'],
  ['Can I transfer leads?','An authorised manager can choose an eligible colleague, give a reason and transfer selected tasks. The timeline retains handover history.'],
  ['Can I track sales performance?','Reports include lead volume, conversion, response times and representative results. Available reports depend on permissions and plan.'],
  ['Can I calculate commissions?','Commission reporting requires an eligible plan and workspace configuration. Administrators can configure commission plans and review results.'],
  ['Can I import leads manually?','Use Add lead to search for an existing contact or enter a new one. Manual entry handles one lead at a time.'],
  ['How do upgrades and downgrades work?','Open Billing, choose a plan and review the effective date, limits and amount. Paid changes require settlement. Downgrades can be scheduled at renewal.'],
  ['What happens when a trial ends?','Depending on billing policy, an unpaid trial moves to the configured free plan or expires. Check Billing for your dates and access.'],
  ['Are messaging charges included?','Channel providers may charge separately. Check your provider agreement and subscription terms before sending messages.'],
  ['What payment methods can I use?','Billing lists the configured methods. Hosted card checkout appears only for eligible invoices when the gateway is enabled.'],
  ['Can I cancel?','A billing administrator can schedule cancellation at the end of the current period. Review the effective date and fallback behaviour in Billing.'],
  ['How is workspace access controlled?','The server checks membership and permissions. Lead access also depends on assignment and team scope. Platform administration requires a separate grant and additional verification.']
];

@Component({selector:'app-faq',template:`
  <div class="questions">
    @for(q of (pricing()?questions.slice(11,16):questions);track q[0]){
      <details><summary>{{q[0]}}</summary><p>{{q[1]}}</p></details>
    }
  </div>`,styles:[`
    .questions{max-width:820px;margin:24px auto}
    details{border-bottom:1px solid #dce2ec}
    summary{cursor:pointer;padding:20px 0;font-weight:600;font-size:17px}
    details[open] summary{color:#095fc7}
    details[open] p{animation:lr-enter .24s ease}
  `]})
export class FaqComponent {readonly pricing=input(false);readonly questions=faqs;}
