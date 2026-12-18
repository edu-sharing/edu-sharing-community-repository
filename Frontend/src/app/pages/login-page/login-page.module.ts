import { NgModule } from '@angular/core';
import { SharedModule } from '../../shared/shared.module';
import { LoginPageRoutingModule } from './login-page-routing.module';
import { LoginPageComponent } from './login-page.component';
import { LoginScopeSelectComponent } from '../../features/scopes/login-scope-select/login-scope-select.component';
import { UrlPipe } from './url.pipe';

@NgModule({
    declarations: [LoginPageComponent, UrlPipe],
    imports: [SharedModule, LoginPageRoutingModule, LoginScopeSelectComponent],
})
export class LoginPageModule {}
