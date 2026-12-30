import { Component, computed, input, output } from '@angular/core';
import { category, label, pretty, Row, series } from './reports';

@Component({
  selector:'app-report-chart',
  template:`
    @if (rows().length && keys().length) {
      <div class="legend">@for(key of keys();track key;let i=$index){
        <span><i [style.background]="colors[i]"></i>{{label(key)}}</span>
      }</div>
      @if(line()){
        <svg viewBox="0 0 600 146" role="img" [attr.aria-label]="label(keys()[0])+' by period'">
          @for(y of [10,50,90,130];track y){<path [attr.d]="'M12 '+y+'H588'" stroke="currentColor" opacity=".12"/>}
          @for(key of keys();track key;let i=$index){
            @for(point of points()[i];track $index){
              @if(point.y!==null){
                @if(point.previous!==null){
                  <line [attr.x1]="point.start" [attr.y1]="point.previous" [attr.x2]="point.x" [attr.y2]="point.y" [attr.stroke]="colors[i]" stroke-width="2.5"/>
                }
                <circle [attr.cx]="point.x" [attr.cy]="point.y" r="4" [attr.fill]="colors[i]" tabindex="0" role="button"
                  [attr.aria-label]="point.title" (click)="pick.emit({row:point.row,key})" (keydown.enter)="pick.emit({row:point.row,key})">
                  <title>{{point.title}}</title>
                </circle>
              }
            }
          }
        </svg>
        <div class="d-flex justify-content-between small text-muted"><span>{{category(rows()[0],bands())}}</span><span>Peak {{pretty(maximum())}}</span><span>{{category(rows()[rows().length-1],bands())}}</span></div>
      } @else {
        <div class="bars">
          @for(row of rows();track $index){
            <div class="bar-row"><span>{{category(row,bands())}}</span>
              <div>@for(key of keys();track key;let i=$index){
                <button type="button" [attr.aria-label]="category(row,bands())+' '+label(key)+' '+pretty(row[key])"
                  (click)="pick.emit({row,key})"><i [style.background]="colors[i]" [style.width.%]="width(row[key])"></i>{{pretty(row[key])}}</button>
              }</div>
            </div>
          }
        </div>
      }
      <details class="mt-2"><summary class="small text-muted">Chart data</summary>
        <div class="table-responsive"><table class="table table-sm">
          <thead><tr><th>Group</th>@for(key of keys();track key){<th>{{label(key)}}</th>}</tr></thead>
          <tbody>@for(row of rows();track $index){<tr><td><button type="button" class="btn btn-link p-0" (click)="pick.emit({row,key:''})">{{category(row,bands())}}</button></td>
            @for(key of keys();track key){<td>{{pretty(row[key])}}</td>}</tr>}</tbody>
        </table></div>
      </details>
    }
  `,
  styles:[`
    :host{display:block;min-width:0}svg{width:100%;max-height:250px;overflow:visible}circle,summary{cursor:pointer}
    circle:hover,circle:focus{stroke:var(--text);stroke-width:2}
    .legend{display:flex;flex-wrap:wrap;gap:1rem;font-size:.8rem;margin:.6rem 0}
    .legend i{display:inline-block;width:.6rem;height:.6rem;border-radius:50%;margin-right:.35rem}
    .bar-row{display:grid;grid-template-columns:32% 1fr;align-items:center;gap:.5rem;font-size:.82rem;overflow-wrap:anywhere}
    .bars{max-height:240px;overflow:auto}
    .bar-row button{display:flex;align-items:center;gap:.5rem;background:none;color:inherit;padding:.25rem;border:0;width:100%;text-align:left}
    .bar-row button:hover{background:color-mix(in srgb,var(--primary) 9%,transparent)}
    .bar-row i{display:block;height:.75rem;border-radius:.2rem}
  `]
})
export class ReportChartComponent {
  readonly name=input.required<string>();
  readonly rows=input.required<Row[]>();
  readonly bands=input('');
  readonly pick=output<{row:Row;key:string}>();
  readonly label=label;readonly pretty=pretty;readonly category=category;
  readonly colors=['#1677ff','#e87835','#08979c'];
  readonly keys=computed(()=>series[this.name()]||[]);
  readonly line=computed(()=>['volume','conversions','response-trend'].includes(this.name()));
  readonly maximum=computed(()=>Math.max(0,...this.rows().flatMap(r=>this.keys().map(k=>Math.abs(Number(r[k]??0))))));
  width(value:number){return Math.abs(value||0)*82/(this.maximum()||1);}
  readonly points=computed(()=>this.keys().map(key=>{
    let previous:number|null=null;
    const step=576/Math.max(1,this.rows().length-1);
    return this.rows().map((row,i)=>{
      const y=row[key]==null?null:130-row[key]*120/(this.maximum()||1);
      const x=this.rows().length===1?300:12+i*step;
      const point={x,y,start:x-step,previous:previous as number|null,row,title:category(row,this.bands())+' · '+label(key)+' '+pretty(row[key])};
      previous=y;
      return point;
    });
  }));
}
