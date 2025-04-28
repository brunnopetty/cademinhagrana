from kivy.app import App
from kivy.lang import Builder
from finance_manager import FinanceManager

class CadeMinhaGranaApp(App):
    def build(self):
        self.title = "Cadê Minha Grana?"
        return FinanceManager()

if name == 'main':
    CadeMinhaGranaApp().run()
