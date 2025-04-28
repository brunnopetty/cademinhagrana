from kivy.properties import (
    NumericProperty, ListProperty, DictProperty,
    ObjectProperty, StringProperty
)
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.popup import Popup
from kivy.uix.label import Label
from kivy.uix.textinput import TextInput
from kivy.uix.spinner import Spinner
from kivy.clock import Clock
from drive_integration import DriveIntegration
from utils import format_currency, validate_currency, calcular_divisao
import json
import os
import uuid
from datetime import datetime
from threading import Thread
import logging

logger = logging.getLogger(name)

class FinanceManager(BoxLayout):
    saldo = NumericProperty(0)
    gastos = ListProperty([])
    categorias = DictProperty()
    data_file = StringProperty('dados.json')
    
    def init(self, **kwargs):
        super().init(**kwargs)
        self.drive = DriveIntegration()
        self.carregar_dados()
        
    def carregar_dados(self):
        """Carrega dados do arquivo JSON"""
        try:
            if os.path.exists(self.data_file):
                with open(self.data_file, 'r') as f:
                    data = json.load(f)
                    self.saldo = data.get('saldo', 0)
                    self.gastos = data.get('gastos', [])
                    self.categorias = data.get('categorias', {
                        'Moradia': '#7D3C98',
                        'Alimentação': '#2ECC71',
                        'Transporte': '#3498DB'
                    })
        except Exception as e:
            logger.error(f"Erro ao carregar dados: {str(e)}")

    def salvar_dados(self):
        """Salva dados no arquivo JSON"""
        try:
            data = {
                'saldo': self.saldo,
                'gastos': self.gastos,
                'categorias': self.categorias
            }
            with open(self.data_file, 'w') as f:
                json.dump(data, f, indent=2)
        except Exception as e:
            logger.error(f"Erro ao salvar dados: {str(e)}")

    def adicionar_gasto(self, nome, valor, categoria, pessoas=[]):
        """Adiciona novo gasto à lista"""
        try:
            # Validação do valor
            if not validate_currency(valor):
                self.mostrar_notificacao("Valor inválido!")
                return False

            valor_total = float(valor)
            valor_individual = calcular_divisao(valor_total, len(pessoas))
            
            gasto = {
                'id': str(uuid.uuid4()),
                'data': datetime.now().isoformat(),
                'nome': nome,
                'valor_total': valor_total,
                'valor_individual': valor_individual,
                'categoria': categoria,
                'dividido_com': pessoas
            }
            
            self.gastos.append(gasto)
            self.saldo -= valor_total
            self.salvar_dados()
            self.atualizar_ui()
            return True
        except Exception as e:
            logger.error(f"Erro ao adicionar gasto: {str(e)}")
            self.mostrar_notificacao("Erro ao adicionar gasto!")
            return False

    def editar_gasto(self, gasto_id, novos_dados):
        """Edita um gasto existente"""
        try:
            for idx, gasto in enumerate(self.gastos):
                if gasto['id'] == gasto_id:
                    # Reverte saldo antigo
                    self.saldo += gasto['valor_total']
                    
                    # Calcula novo valor individual
                    novos_dados['valor_individual'] = calcular_divisao(
                        novos_dados['valor_total'],
                        len(novos_dados['dividido_com'])
                    )
                    
                    # Atualiza gasto
                    self.gastos[idx] = {gasto, novos_dados}
                    # Atualiza saldo
                    self.saldo -= novos_dados['valor_total']
                    self.salvar_dados()
                    self.atualizar_ui()
                    return True
            return False
        except Exception as e:
            logger.error(f"Erro ao editar gasto: {str(e)}")
            self.mostrar_notificacao("Erro ao editar gasto!")
            return False

    def excluir_gasto(self, gasto_id):
        """Remove um gasto da lista"""
        try:
            for gasto in self.gastos:
                if gasto['id'] == gasto_id:
                    self.saldo += gasto['valor_total']
                    self.gastos.remove(gasto)
                    self.salvar_dados()
                    self.atualizar_ui()
                    return True
            return False
        except Exception as e:
            logger.error(f"Erro ao excluir gasto: {str(e)}")
            self.mostrar_notificacao("Erro ao excluir gasto!")
            return False

    def adicionar_categoria(self, nome, cor):
        """Adiciona nova categoria"""
        if nome and nome not in self.categorias:
            self.categorias[nome] = cor
            self.salvar_dados()
            self.atualizar_ui()
            return True
        self.mostrar_notificacao("Categoria inválida!")
        return False

    def remover_categoria(self, nome):
        """Remove categoria existente"""
        if nome in self.categorias:
            del self.categorias[nome]
            self.salvar_dados()
            self.atualizar_ui()
            return True
        self.mostrar_notificacao("Categoria não encontrada!")
        return False

    def fazer_backup(self):
        """Inicia backup na nuvem"""
        def callback_sucesso(sucesso, _):
            if sucesso:
                self.mostrar_notificacao("Backup realizado com sucesso!")
            else:
                self.mostrar_notificacao("Falha no backup!")

        Thread(target=lambda: self.drive.enviar_backup(
            self.data_file,
            callback_sucesso
        )).start()

    def restaurar_backup(self):
        """Restaura dados da nuvem"""
        def callback_sucesso(sucesso):
            if sucesso:
                self.carregar_dados()
                self.atualizar_ui()
                self.mostrar_notificacao("Dados restaurados!")
            else:
                self.mostrar_notificacao("Falha na restauração!")

        Thread(target=lambda: self.drive.baixar_backup(
            self.data_file,
            callback_sucesso
        )).start()

    def atualizar_ui(self):
        """Força atualização da interface"""
        self.ids.gastos_container.clear_widgets()
        for gasto in self.gastos:
            self.ids.gastos_container.add_widget(
                ExpenseRow(
                    categoria=gasto['categoria'],
                    nome=gasto['nome'],
                    valor_total=gasto['valor_total'],
                    valor_individual=gasto['valor_individual'],
                    cor_categoria=self.categorias[gasto['categoria']],
                    editar=lambda g=gasto: self.mostrar_popup_edicao(g),
                    excluir=lambda g=gasto: self.excluir_gasto(g['id'])
                )
            )

    def mostrar_popup_gasto(self):
        """Exibe popup para novo gasto"""
        content = BoxLayout(orientation='vertical', spacing=10, padding=10)
        
        # Campos do formulário
        nome_input = TextInput(hint_text="Nome do gasto")
        valor_input = TextInput(hint_text="Valor (R$)", input_filter='float')
        pessoas_input = TextInput(hint_text="Dividir com (nomes separados por vírgula)")
        
        # Seletor de categoria
        spinner = Spinner(
            text='Selecione a Categoria',
        values=list(self.categorias.keys())
        )
        
        # Botões
        btn_salvar = Button(
            text="Adicionar",
            on_press=lambda _: self.processar_novo_gasto(
                nome_input.text,
                valor_input.text,
                spinner.text,
                [p.strip() for p in pessoas_input.text.split(',') if p.strip()]
            )
        )
        
        content.add_widget(spinner)
        content.add_widget(nome_input)
        content.add_widget(valor_input)
        content.add_widget(pessoas_input)
        content.add_widget(btn_salvar)
        
        self.popup = Popup(
            title="Novo Gasto",
            content=content,
            size_hint=(0.8, 0.6)
        )
        self.popup.open()

    def processar_novo_gasto(self, nome, valor, categoria, pessoas):
        """Processa dados do popup"""
        if not all([nome, valor, categoria]):
            self.mostrar_notificacao("Preencha todos os campos!")
            return
            
        if categoria not in self.categorias:
            self.mostrar_notificacao("Categoria inválida!")
            return
            
        if self.adicionar_gasto(nome, valor, categoria, pessoas):
            self.popup.dismiss()

    def mostrar_popup_edicao(self, gasto):
        """Exibe popup para edição de gasto"""
        content = BoxLayout(orientation='vertical', spacing=10, padding=10)
        
        # Campos pré-preenchidos
        nome_input = TextInput(text=gasto['nome'])
        valor_input = TextInput(text=str(gasto['valor_total']))
        pessoas_input = TextInput(text=', '.join(gasto['dividido_com']))
        
        # Seletor de categoria
        spinner = Spinner(
            text=gasto['categoria'],
            values=list(self.categorias.keys())
        )
        
        # Botões
        btn_salvar = Button(
            text="Salvar",
            on_press=lambda _: self.processar_edicao(
                gasto['id'],
                nome_input.text,
                valor_input.text,
                spinner.text,
                [p.strip() for p in pessoas_input.text.split(',') if p.strip()]
            )
        )
        
        content.add_widget(spinner)
        content.add_widget(nome_input)
        content.add_widget(valor_input)
        content.add_widget(pessoas_input)
        content.add_widget(btn_salvar)
        
        self.popup = Popup(
            title="Editar Gasto",
            content=content,
            size_hint=(0.8, 0.6)
        )
        self.popup.open()

    def processar_edicao(self, gasto_id, nome, valor, categoria, pessoas):
        """Processa edição de gasto"""
        if not all([nome, valor, categoria]):
            self.mostrar_notificacao("Preencha todos os campos!")
            return
            
        try:
            novos_dados = {
                'nome': nome,
                'valor_total': float(valor),
                'categoria': categoria,
                'dividido_com': pessoas
            }
            
            if self.editar_gasto(gasto_id, novos_dados):
                self.popup.dismiss()
        except ValueError:
            self.mostrar_notificacao("Valor inválido!")

    def mostrar_notificacao(self, mensagem):
        """Exibe notificação na UI"""
        Popup(
            title="Aviso",
            content=Label(text=mensagem),
            size_hint=(0.6, 0.3)
        ).open()
