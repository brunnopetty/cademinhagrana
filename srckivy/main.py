# src/main.py
from kivy.app import App
from kivy.lang import Builder
from kivy.core.window import Window
from finance_manager import FinanceManager

# Configuração inicial da janela
Window.clearcolor = (0.12, 0.12, 0.12, 1)  # Fundo escuro
Window.size = (360, 640)  # Tamanho mobile

# Carrega o arquivo de interface
Builder.load_file('src/finance.kv')

class CadeMinhaGranaApp(App):
    def init(self, **kwargs):
        super().init(**kwargs)
        self.title = "Cadê Minha Grana?"
        
    def build(self):
        """Configuração principal do aplicativo"""
        try:
            self.icon = 'assets/icons/app_icon.png'
            return FinanceManager()
        except Exception as e:
            self.show_error("Erro ao iniciar o aplicativo!")
            raise

    def on_start(self):
        """Ações ao iniciar o app"""
        self.root.drive.autenticar(self.autenticacao_callback)

    def autenticacao_callback(self, sucesso):
        """Trata resultado da autenticação no Google Drive"""
        if not sucesso:
            self.show_error("Falha na autenticação com o Google Drive!")

    def show_error(self, mensagem):
        """Exibe mensagem de erro global"""
        from kivy.uix.popup import Popup
        from kivy.uix.label import Label
        
        Popup(
            title='Erro',
            content=Label(text=mensagem),
            size_hint=(0.8, 0.4)
        ).open()

if name == 'main':
    try:
        CadeMinhaGranaApp().run()
    except Exception as e:
        print(f"Erro crítico: {str(e)}")
