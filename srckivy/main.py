# Criar elementos de interface
        for categoria, gastos in gastos_por_categoria.items():
            box_categoria = BoxLayout(orientation='vertical', size_hint_y=None)
            box_categoria.add_widget(Label(
                text=categoria,
                color=self.categorias[categoria],
                size_hint_y=None,
                height=40,
                font_size='16sp'
            ))
            
            for gasto in gastos:
                box_categoria.add_widget(self._criar_linha_gasto(gasto))
            
            self.scroll_container.add_widget(box_categoria)

    def _criar_linha_gasto(self, gasto):
        """Cria uma linha de gasto otimizada"""
        linha = BoxLayout(
            orientation='horizontal',
            size_hint_y=None,
            height=50,
            spacing=5
        )
        
        # Elementos da linha
        linha.add_widget(Label(
            text=gasto['categoria'], 
            size_hint=(0.2, 1),
            color=(0.5, 0.3, 0.8, 1)
        ))
        linha.add_widget(Label(
            text=gasto['nome'], 
            size_hint=(0.3, 1),
            halign='left'
        ))
        linha.add_widget(Label(
            text=f"Total: R$ {gasto['valor_total']:.2f}",
            size_hint=(0.25, 1)
        ))
        linha.add_widget(Label(
            text=f"Individual: R$ {gasto['valor_individual']:.2f}",
            size_hint=(0.25, 1)
        ))
        
        # Botões de ação
        btn_editar = Button(
            text='Editar',
            size_hint=(0.1, 1),
            background_color=(0.3, 0.6, 1, 1),
            on_press=lambda x, g=gasto: self.mostrar_popup_edicao(g)
        )
        btn_excluir = Button(
            text='Excluir',
            size_hint=(0.1, 1),
            background_color=(1, 0.2, 0.2, 1),
            on_press=lambda x, g=gasto: self.excluir_gasto(g['id'])
        )
        
        linha.add_widget(btn_editar)
        linha.add_widget(btn_excluir)
        
        return linha

    def mostrar_popup_gasto(self, instance):
        """Mostra popup para novo gasto"""
        content = BoxLayout(orientation='vertical', spacing=15, padding=10)
        spinner = Spinner(
            text='Selecione a Categoria',
            values=list(self.categorias.keys()),
            size_hint=(1, 0.2)
        )
        
        # ... (restante do código do popup mantido)

    def _salvar_async(self, gasto_id, categoria):
        """Salva os dados em thread separada"""
        try:
            # ... (lógica de salvamento)
            
            # Atualizar UI na thread principal
            Clock.schedule_once(lambda dt: self._atualizar_apos_salvamento())
        except Exception as e:
            logger.error(f"Erro ao salvar: {str(e)}")
            Clock.schedule_once(lambda dt: self._mostrar_erro("Falha ao salvar dados!"))

    def _atualizar_apos_salvamento(self):
        """Atualiza a interface após salvamento"""
        self.atualizar_lista_gastos()
        self.cabecalho.text = f"Saldo Atual: R$ {self.saldo:.2f}"
        self.popup.dismiss()

    def excluir_gasto(self, gasto_id):
        """Exclui gasto com confirmação"""
        confirm_popup = Popup(
            title="Confirmar Exclusão",
            content=BoxLayout(
                orientation='vertical',
                children=[
                    Label(text="Deseja realmente excluir este gasto?"),
                    Button(
                        text="Confirmar",
                        on_press=lambda x: self._excluir_gasto_thread(gasto_id)
                    )
                ]
            ),
            size_hint=(0.6, 0.3)
        )
        confirm_popup.open()

    def _excluir_gasto_thread(self, gasto_id):
        """Executa exclusão em thread separada"""
      try:
            gasto = next(g for g in self.gastos if g['id'] == gasto_id)
            self.saldo += gasto['valor_total']
            self.gastos = [g for g in self.gastos if g['id'] != gasto_id]
            
            # Atualizar UI na thread principal
            Clock.schedule_once(lambda dt: self._atualizar_apos_exclusao())
            self._salvar_dados()
        except Exception as e:
            logger.error(f"Erro ao excluir: {str(e)}")
            Clock.schedule_once(lambda dt: self._mostrar_erro("Falha ao excluir gasto!"))

    def _atualizar_apos_exclusao(self):
        """Atualiza interface após exclusão"""
        self.atualizar_lista_gastos()
        self.cabecalho.text = f"Saldo Atual: R$ {self.saldo:.2f}"

    def _mostrar_erro(self, mensagem):
        """Mostra mensagem de erro"""
        Popup(
            title="Erro",
            content=Label(text=mensagem),
            size_hint=(0.6, 0.3)
        ).open()

class CadeMinhaGranaApp(App):
    def build(self):
        return FinanceApp()

if name == 'main':
    CadeMinhaGranaApp().run()
