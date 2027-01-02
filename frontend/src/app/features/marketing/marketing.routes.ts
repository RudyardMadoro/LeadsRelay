import { Routes } from '@angular/router';
import { homeGuard } from '../../core/guards/access';
import { MarketingLayoutComponent } from './marketing-layout.component';
import { publicPages } from './product';

const detail = () => import('./detail.component').then(m=>m.DetailComponent);
const form = () => import('./enquiry.component').then(m=>m.EnquiryComponent);
const components:Record<string,NonNullable<Routes[number]['loadComponent']>>={
  '':()=>import('./home.component').then(m=>m.HomeComponent),
  pricing:()=>import('./pricing.component').then(m=>m.PricingComponent),
  contact:form,'book-demo':form
};

export const marketingRoutes: Routes = [{
  path:'', component:MarketingLayoutComponent, children:[
    ...publicPages.flatMap(page=>{
      const route:Routes[number]={path:page.path,pathMatch:'full',title:page.title,data:page,
        loadComponent:components[page.path]||detail,canActivate:page.path?[]:[homeGuard]};
      if(['integrations/instagram','integrations/messenger','integrations/whatsapp'].includes(page.path))
        return [route,{...route,path:page.path.replace('integrations/','channels/')}];
      return [route];
    }),
    {path:'**',title:'Page not found · LeadsRelay',loadComponent:detail}
  ]
}];
